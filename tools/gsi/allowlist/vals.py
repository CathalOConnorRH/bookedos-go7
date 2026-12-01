# SPDX-License-Identifier: AGPL-3.0-only
import sys,re
lines=open(sys.argv[1]).read().splitlines()
cur=None;out={}
for l in lines:
    m=re.match(r'\s+resource 0x\w+ (\S+)',l)
    if m: cur=m.group(1); out[cur]=[]; continue
    if cur and l.strip().startswith('()'): out[cur].append(l.strip()[:200])
    elif cur and out.get(cur) and l.strip().startswith('['): out[cur].append(l.strip()[:200])
for k,v in out.items(): print(k, '|', ' ; '.join(v)[:260])
