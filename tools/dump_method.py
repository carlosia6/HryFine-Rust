import re,sys
sys.stdout.reconfigure(encoding='utf-8', errors='replace')
path, meth = sys.argv[1], sys.argv[2]
lines=open(path,encoding='utf-8',errors='replace').read().split('\n')
out=[]
i=0
while i < len(lines):
    if re.match(r"\s+name\s+:\s+'"+re.escape(meth)+r"'", lines[i]):
        # only method blocks where previous nonempty line is '#'
        j=i-1
        while j>=0 and not lines[j].strip(): j-=1
        if j>=0 and re.match(r'\s+#\d+', lines[j]):
            k=i
            while k < len(lines) and not re.match(r'\s+#\d+\s+:', lines[k]) and 'Virtual methods' not in lines[k]:
                k+=1
            block=lines[i:k]
            # print only instruction lines and name/type/insns
            for b in block:
                m=re.search(r'\|([0-9a-f]{4}):\s*(.*)', b)
                if m:
                    txt=m.group(2)
                    # strip comments after // for brevity unless string
                    out.append(f"{m.group(1)}: {txt}")
                elif re.match(r"\s+(name|type|access)\s+:", b):
                    out.append(b.strip())
            out.append('-----')
    i+=1
print('\n'.join(out))

