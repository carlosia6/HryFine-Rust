import os,re,glob
root=r'analysis\classes5'
for f in glob.glob(root+'\\*.txt'):
    b=os.path.basename(f)
    if not re.search(r'(SettingIssuedUtils|WatchFace|Dial|IssuedUtil|GeneralUtils)',b): continue
    try: t=open(f,encoding='utf-8',errors='ignore').read()
    except: continue
    names=set(re.findall(r"name\s*:\s*'([^']+)'",t))
    hits=[n for n in names if re.search(r'watch|dial|face|language|unit|sedentary|drink|alarm|bright|raise|gesture|disturb|oxygen|temp|heart|photo|screen|wrist|vibrat|timeFormat|TimeSystem',n,re.I)]
    if hits:
        print('==',b); print(', '.join(sorted(hits))[:2500])
