use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use md5::{Digest, Md5};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};
use tauri::{Manager, State};

const BASE: &str = "https://dial.lhzl666.com/api/";
const APPID: &str = "hfa6481b99d";
const BUNDLE_ID: &str = "3";
const SIGN_KEY: &str = "5317efb0d5949ae2144d3c8040cafdbb";
const UA: &str = "Mozilla/5.0 (Linux; Android 15; Infinix X6873) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

#[derive(Clone)]
struct GuestSession {
    authcode: String,
    expires_at: u64,
}

struct AppState {
    client: reqwest::Client,
    session: Mutex<Option<GuestSession>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FetchedDial {
    id: u64,
    code: String,
    name: String,
    size: usize,
    data_b64: String,
}

#[derive(Serialize, Deserialize)]
struct CachedDial {
    id: u64,
    code: String,
    name: String,
}

/// El catálogo de la tienda cambia poco: se guarda 24 h en disco.
const LIST_CACHE_TTL_SECS: u64 = 24 * 60 * 60;

fn cache_root(app: &tauri::AppHandle) -> Option<PathBuf> {
    let base = app.path().app_cache_dir().ok()?;
    let root = base.join("hryfire");
    fs::create_dir_all(&root).ok()?;
    Some(root)
}

fn cache_dir(root: &Path, name: &str) -> Option<PathBuf> {
    let dir = root.join(name);
    fs::create_dir_all(&dir).ok()?;
    Some(dir)
}

fn cache_read(path: &Path, max_age_secs: Option<u64>) -> Option<String> {
    let meta = fs::metadata(path).ok()?;
    if let Some(max_age) = max_age_secs {
        let modified = meta.modified().ok()?;
        let age = SystemTime::now().duration_since(modified).ok()?.as_secs();
        if age > max_age {
            return None;
        }
    }
    fs::read_to_string(path).ok()
}

fn cache_write(path: &Path, data: &str) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    // Escritura atómica aproximada: primero a un temporal y luego rename.
    let tmp = path.with_extension("tmp");
    if fs::write(&tmp, data.as_bytes()).is_ok() {
        let _ = fs::rename(&tmp, path);
    }
}

fn cache_write_bytes(path: &Path, data: &[u8]) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let tmp = path.with_extension("tmp");
    if fs::write(&tmp, data).is_ok() {
        let _ = fs::rename(&tmp, path);
    }
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn md5_hex(data: &[u8]) -> String {
    let mut h = Md5::new();
    h.update(data);
    hex::encode(h.finalize())
}

fn make_sign(params: &BTreeMap<String, String>) -> String {
    let mut raw = String::new();
    for (k, v) in params {
        if !v.is_empty() && v != "0" {
            raw.push_str(k);
            raw.push('=');
            raw.push_str(v);
            raw.push('&');
        }
    }
    raw.push_str("key=");
    raw.push_str(SIGN_KEY);
    hex::encode_upper(Md5::digest(raw.as_bytes()))
}

fn finalize_params(params: &mut BTreeMap<String, String>, auth: Option<&str>) {
    params.insert("appid".into(), APPID.into());
    params.insert("bundle_id".into(), BUNDLE_ID.into());
    params.insert("lang".into(), "es".into());
    params.insert("nonce".into(), format!("{}", rand::thread_rng().next_u32() % 1_000_000));
    params.insert("timestamp".into(), now_secs().to_string());
    if let Some(a) = auth {
        if !a.is_empty() {
            params.insert("authcode".into(), a.to_string());
        }
    }
    let sign = make_sign(params);
    params.insert("sign".into(), sign);
}

fn short(text: &str, max: usize) -> String {
    let t: String = text.chars().take(max).collect();
    t
}

async fn api_get(
    client: &reqwest::Client,
    path: &str,
    mut params: BTreeMap<String, String>,
    auth: Option<&str>,
) -> Result<Value, String> {
    finalize_params(&mut params, auth);
    let resp = client
        .get(format!("{BASE}{path}"))
        .query(&params)
        .header(reqwest::header::USER_AGENT, UA)
        .header(reqwest::header::ACCEPT, "application/json")
        .send()
        .await
        .map_err(|e| format!("Sin conexión con la tienda: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("Respuesta ilegible: {e}"))?;
    if !status.is_success() {
        return Err(format!("Tienda respondió HTTP {}: {}", status.as_u16(), short(&text, 120)));
    }
    serde_json::from_str(&text).map_err(|e| format!("JSON inválido de la tienda: {e}"))
}

async fn api_post(
    client: &reqwest::Client,
    path: &str,
    mut params: BTreeMap<String, String>,
    auth: Option<&str>,
) -> Result<Value, String> {
    finalize_params(&mut params, auth);
    let resp = client
        .post(format!("{BASE}{path}"))
        .form(&params)
        .header(reqwest::header::USER_AGENT, UA)
        .header(reqwest::header::ACCEPT, "application/json")
        .send()
        .await
        .map_err(|e| format!("Sin conexión con la tienda: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("Respuesta ilegible: {e}"))?;
    if !status.is_success() {
        return Err(format!("Tienda respondió HTTP {}: {}", status.as_u16(), short(&text, 120)));
    }
    serde_json::from_str(&text).map_err(|e| format!("JSON inválido de la tienda: {e}"))
}

fn api_error(v: &Value) -> String {
    let code = v.get("code").and_then(|c| c.as_str()).unwrap_or("error");
    let msg = v.get("msg").and_then(|m| m.as_str()).unwrap_or("error desconocido");
    format!("{code}: {msg}")
}

async fn login_guest(client: &reqwest::Client) -> Result<GuestSession, String> {
    let mut raw = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut raw);
    let uuid = hex::encode(raw);
    let mut p = BTreeMap::new();
    p.insert("uuid".into(), uuid);
    p.insert("pid".into(), String::new());
    let v = api_post(client, "login_anonymous/login", p, None).await?;
    if v.get("code").and_then(|c| c.as_str()) != Some("success") {
        return Err(format!("No se pudo abrir sesión anónima: {}", api_error(&v)));
    }
    let data = v.get("data").ok_or("Respuesta de login sin datos")?;
    let authcode = data
        .get("authcode")
        .and_then(|a| a.as_str())
        .ok_or("Login sin authcode")?
        .to_string();
    let expires_in = data.get("expires_in").and_then(|e| e.as_u64()).unwrap_or(3600);
    Ok(GuestSession {
        authcode,
        expires_at: now_secs().saturating_add(expires_in.saturating_sub(120)),
    })
}

async fn ensure_auth(state: &AppState) -> Result<String, String> {
    if let Some(s) = state.session.lock().unwrap().clone() {
        if s.expires_at > now_secs() {
            return Ok(s.authcode);
        }
    }
    let s = login_guest(&state.client).await?;
    let code = s.authcode.clone();
    *state.session.lock().unwrap() = Some(s);
    Ok(code)
}

fn decode_dial(raw: &str) -> Result<Vec<u8>, String> {
    let mut s = raw.trim().to_string();
    // Transformación observada en StringUtils.decodeInfo de HryFine 3.8.26.
    s = s.replace(&md5_hex(b"ZZ22"), "=");
    s = s.replace(&md5_hex(b"Z22Z"), "+");
    s = s.replace(&md5_hex(b"XGHJ"), "/");
    let cleaned: String = s.chars().filter(|c| !c.is_whitespace()).collect();
    B64.decode(cleaned.as_bytes())
        .map_err(|e| format!("La esfera descargada no es base64 válido: {e}"))
}

#[tauri::command]
async fn store_list(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    rid: u32,
    shape: u32,
    format_id: String,
    binsize: u64,
    page: u32,
    limit: u32,
    feature: Option<String>,
    force: Option<bool>,
) -> Result<Value, String> {
    let feature_name = feature.unwrap_or_else(|| "1F".into());
    let page = page.max(1);
    let limit = limit.clamp(1, 100);
    let root = cache_root(&app);
    let cache_path = root
        .as_ref()
        .and_then(|r| cache_dir(r, "lists"))
        .map(|d| d.join(format!("{rid}-{shape}-{format_id}-{binsize}-{page}-{limit}-{feature_name}.json")));

    // 1. Caché en disco (24 h) para no pedir la lista a la API cada vez que se abre la app.
    if !force.unwrap_or(false) {
        if let Some(p) = &cache_path {
            if let Some(text) = cache_read(p, Some(LIST_CACHE_TTL_SECS)) {
                if let Ok(v) = serde_json::from_str::<Value>(&text) {
                    return Ok(v);
                }
            }
        }
    }

    // 2. Red; si falla, se devuelve la última copia en caché aunque esté caducada.
    let mut p = BTreeMap::new();
    p.insert("page".into(), page.to_string());
    p.insert("limit".into(), limit.to_string());
    p.insert("rid".into(), rid.to_string());
    p.insert("shape".into(), shape.to_string());
    p.insert("format_id".into(), format_id);
    p.insert("feature".into(), feature_name);
    p.insert("is_payment".into(), "0".into());
    p.insert("binsize".into(), binsize.to_string());
    p.insert("sort".into(), "add_time".into());
    match api_get(&state.client, "dial/get_list", p, None).await {
        Ok(v) => {
            if v.get("code").and_then(|c| c.as_str()) != Some("success") {
                return Err(api_error(&v));
            }
            let data = v.get("data").cloned().unwrap_or(Value::Null);
            if let Some(cp) = &cache_path {
                cache_write(cp, &data.to_string());
            }
            Ok(data)
        }
        Err(e) => {
            if let Some(cp) = &cache_path {
                if let Some(text) = cache_read(cp, None) {
                    if let Ok(v) = serde_json::from_str::<Value>(&text) {
                        return Ok(v);
                    }
                }
            }
            Err(e)
        }
    }
}

#[tauri::command]
async fn store_fetch(app: tauri::AppHandle, state: State<'_, AppState>, id: u64) -> Result<FetchedDial, String> {
    // 0. Si ya se descargó antes, se reutiliza el .bin guardado (permite reinstalar sin red).
    let root = cache_root(&app);
    let dial_dir = root.as_ref().and_then(|r| cache_dir(r, "dials"));
    let bin_path = dial_dir.as_ref().map(|d| d.join(format!("{id}.bin")));
    let meta_path = dial_dir.as_ref().map(|d| d.join(format!("{id}.json")));
    if let (Some(bp), Some(mp)) = (&bin_path, &meta_path) {
        if let (Ok(bytes), Some(meta_text)) = (fs::read(bp), cache_read(mp, None)) {
            if !bytes.is_empty() {
                if let Ok(meta) = serde_json::from_str::<CachedDial>(&meta_text) {
                    return Ok(FetchedDial {
                        id: meta.id,
                        code: meta.code,
                        name: meta.name,
                        size: bytes.len(),
                        data_b64: B64.encode(&bytes),
                    });
                }
            }
        }
    }

    // 1. Detalle público: comprobar que la esfera es gratuita antes de pedirla.
    let mut p = BTreeMap::new();
    p.insert("id".into(), id.to_string());
    let detail = api_get(&state.client, "dial/get_detail", p, None).await?;
    if detail.get("code").and_then(|c| c.as_str()) != Some("success") {
        return Err(api_error(&detail));
    }
    let dd = detail.get("data").cloned().unwrap_or(Value::Null);
    let price = dd.get("price").and_then(|x| x.as_str()).unwrap_or("1");
    if price != "0.00" && price != "0" {
        return Err(format!("Esta esfera es de pago ({price}) y HryFine Rust solo descarga esferas gratuitas."));
    }
    let title = dd.get("title").and_then(|x| x.as_str()).unwrap_or("").to_string();
    let name = dd
        .get("alias_en")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .or_else(|| dd.get("alias").and_then(|x| x.as_str()))
        .unwrap_or("Esfera")
        .to_string();

    // 2. Sesión anónima (sin datos personales) para reclamar la esfera gratuita.
    let auth = ensure_auth(&state).await?;
    let mut order = BTreeMap::new();
    order.insert("buy_num".into(), "1".into());
    order.insert("dial_id".into(), id.to_string());
    order.insert("client".into(), "Smartwatch".into());
    let order_res = api_post(&state.client, "order/create_order_by_now", order, Some(&auth)).await;
    let order_err = match order_res {
        Ok(v) if v.get("code").and_then(|c| c.as_str()) == Some("success") => None,
        Ok(v) => Some(api_error(&v)),
        Err(e) => Some(e),
    };

    // 3. Detalle de propietario con la URL del .bin.
    let mut op = BTreeMap::new();
    op.insert("dail_id".into(), id.to_string());
    let owner = api_get(&state.client, "order/get_owner_detail", op, Some(&auth)).await?;
    if owner.get("code").and_then(|c| c.as_str()) != Some("success") {
        let own_err = api_error(&owner);
        return Err(match order_err {
            Some(o) => format!("No se pudo obtener la esfera ({own_err}; pedido: {o})"),
            None => format!("No se pudo obtener la esfera ({own_err})"),
        });
    }
    let od = owner.get("data").cloned().unwrap_or(Value::Null);
    let bin_url = od.get("bin_file").and_then(|x| x.as_str()).unwrap_or("");
    if bin_url.is_empty() {
        return Err("La tienda no devolvió enlace de descarga para esta esfera.".into());
    }
    let code = od
        .get("title")
        .and_then(|x| x.as_str())
        .filter(|s| !s.is_empty())
        .unwrap_or(&title)
        .to_string();

    // 4. Descarga del archivo (texto base64 ofuscado) y decodificación.
    let resp = state
        .client
        .get(bin_url)
        .header(reqwest::header::USER_AGENT, UA)
        .send()
        .await
        .map_err(|e| format!("No se pudo descargar la esfera: {e}"))?;
    let status = resp.status();
    let text = resp.text().await.map_err(|e| format!("Descarga ilegible: {e}"))?;
    if !status.is_success() {
        return Err(format!("Descarga de esfera falló (HTTP {})", status.as_u16()));
    }
    let bytes = decode_dial(&text)?;
    if bytes.is_empty() {
        return Err("La esfera descargada está vacía.".into());
    }
    // Guardar el binario y sus metadatos para reinstalaciones sin red.
    if let (Some(bp), Some(mp)) = (&bin_path, &meta_path) {
        cache_write_bytes(bp, &bytes);
        let meta = CachedDial { id, code: code.clone(), name: name.clone() };
        if let Ok(meta_text) = serde_json::to_string(&meta) {
            cache_write(mp, &meta_text);
        }
    }
    Ok(FetchedDial {
        id,
        code,
        name,
        size: bytes.len(),
        data_b64: B64.encode(bytes),
    })
}

/// Detecta el tipo real de la imagen por sus primeros bytes. El CDN de la
/// tienda a veces responde `application/octet-stream` o un MIME genérico;
/// si se usaba ese valor, la WebView no podía decodificar la miniatura.
fn sniff_image_mime(bytes: &[u8]) -> Option<&'static str> {
    if bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]) {
        return Some("image/png");
    }
    if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        return Some("image/gif");
    }
    if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        return Some("image/jpeg");
    }
    if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Some("image/webp");
    }
    if bytes.starts_with(b"BM") {
        return Some("image/bmp");
    }
    let head = std::str::from_utf8(&bytes[..bytes.len().min(256)]).ok()?;
    let trimmed = head.trim_start();
    if trimmed.starts_with("<svg") || trimmed.starts_with("<?xml") {
        return Some("image/svg+xml");
    }
    None
}

#[tauri::command]
async fn store_thumb(app: tauri::AppHandle, state: State<'_, AppState>, url: String) -> Result<String, String> {
    let parsed = reqwest::Url::parse(&url).map_err(|_| "URL de imagen inválida".to_string())?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return Err("Esquema de imagen no permitido".into());
    }
    match parsed.host_str() {
        Some("hrycdn.768.plus") => {}
        _ => return Err("La imagen no pertenece al CDN de la tienda".into()),
    }
    // Las miniaturas se guardan en disco: segunda apertura = cero peticiones.
    let thumb_dir = cache_root(&app).and_then(|r| cache_dir(&r, "thumbs"));
    let hash = md5_hex(url.as_bytes());
    let img_path = thumb_dir.as_ref().map(|d| d.join(format!("{hash}.img")));
    let mime_path = thumb_dir.as_ref().map(|d| d.join(format!("{hash}.mime")));
    let cached = || -> Option<String> {
        let ip = img_path.as_ref()?;
        let bytes = fs::read(ip).ok()?;
        if bytes.is_empty() || bytes.len() > 3_000_000 {
            return None;
        }
        // Se recalcula el MIME a partir del contenido para corregir cachés
        // antiguas que guardaron un tipo incorrecto.
        let mime = sniff_image_mime(&bytes)
            .map(|s| s.to_string())
            .or_else(|| {
                mime_path
                    .as_ref()
                    .and_then(|mp| cache_read(mp, None))
                    .filter(|m| m.starts_with("image/"))
            })
            .unwrap_or_else(|| "image/png".to_string());
        Some(format!("data:{};base64,{}", mime, B64.encode(&bytes)))
    };
    if let Some(hit) = cached() {
        return Ok(hit);
    }
    eprintln!("[hryfire] store_thumb GET {}", url);
    // El CDN puede cerrar conexiones de forma intermitente en redes móviles;
    // reintentamos antes de rendirnos (el frontend además prueba la URL directa).
    let resp = {
        let mut attempt = 0u32;
        loop {
            attempt += 1;
            let sent = state
                .client
                .get(parsed.clone())
                .header(reqwest::header::USER_AGENT, UA)
                .header(reqwest::header::ACCEPT, "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .header(reqwest::header::REFERER, "https://dial.lhzl666.com/")
                .send()
                .await;
            match sent {
                Ok(r) => break r,
                Err(e) => {
                    eprintln!("[hryfire] store_thumb error de red (intento {}): {}", attempt, e);
                    if attempt >= 3 {
                        return cached().ok_or_else(|| format!("No se pudo cargar la vista previa: {e}"));
                    }
                    std::thread::sleep(std::time::Duration::from_millis(180));
                    // Si otra tarjeta ya descargó y cacheó esta misma imagen, se reutiliza.
                    if let Some(hit) = cached() {
                        return Ok(hit);
                    }
                }
            }
        }
    };
    if !resp.status().is_success() {
        eprintln!("[hryfire] store_thumb HTTP {}", resp.status().as_u16());
        return cached().ok_or_else(|| format!("Vista previa no disponible (HTTP {})", resp.status().as_u16()));
    }
    if let Some(len) = resp.content_length() {
        if len > 3_000_000 {
            return Err("Vista previa demasiado grande".into());
        }
    }
    let header_mime = resp
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.split(';').next().unwrap_or("").trim().to_ascii_lowercase())
        .filter(|s| s.starts_with("image/") && s != "image/*")
        .unwrap_or_default();
    let bytes = match resp.bytes().await {
        Ok(b) => b,
        Err(e) => return cached().ok_or_else(|| format!("Vista previa ilegible: {e}")),
    };
    if bytes.len() > 3_000_000 {
        return Err("Vista previa demasiado grande".into());
    }
    let sniffed = sniff_image_mime(&bytes);
    let mime = sniffed
        .map(|s| s.to_string())
        .or_else(|| if header_mime.is_empty() { None } else { Some(header_mime) })
        .unwrap_or_else(|| "image/png".to_string());
    eprintln!("[hryfire] store_thumb ok {} bytes mime={} sniff={:?}", bytes.len(), mime, sniffed);
    if let (Some(ip), Some(mp)) = (&img_path, &mime_path) {
        cache_write_bytes(ip, &bytes);
        cache_write(mp, &mime);
    }
    Ok(format!("data:{};base64,{}", mime, B64.encode(&bytes)))
}

#[tauri::command]
fn store_forget_session(state: State<'_, AppState>) -> bool {
    *state.session.lock().unwrap() = None;
    true
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(40))
        .connect_timeout(std::time::Duration::from_secs(15))
        .build()
        .expect("HTTP client");
    tauri::Builder::default()
        .manage(AppState {
            client,
            session: Mutex::new(None),
        })
        // Plugin nativo "ble": en Android las llamadas plugin:ble|* se reenvían a BlePlugin.kt.
        .plugin(tauri::plugin::Builder::<tauri::Wry>::new("ble").build())
        .invoke_handler(tauri::generate_handler![store_list, store_fetch, store_thumb, store_forget_session])
        .run(tauri::generate_context!())
        .expect("error al iniciar HryFine Rust");
}
