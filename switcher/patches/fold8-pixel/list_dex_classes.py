import zipfile,struct,sys,re
# Lists the classes of every dex in an APK, including each dex of a version 041 container
# (Android 15+ images ship one classes.dex holding several dex files, one after another; their
# header offsets are from the start of the container).
with zipfile.ZipFile(sys.argv[1]) as z:
 for name in z.namelist():
  if not name.endswith('.dex'):continue
  d=z.read(name)
  u=lambda o:struct.unpack_from('<I',d,o)[0]
  h=0
  while h<len(d):
   assert d[h:h+4]==b'dex\n',(name,h)
   strings=[]
   for i in range(u(h+56)):
    p=u(u(h+60)+i*4)
    while d[p]&128:p+=1
    p+=1
    strings.append(d[p:d.index(b'\0',p)].decode('utf-8','replace'))
   types=[strings[u(u(h+68)+i*4)] for i in range(u(h+64))]
   for i in range(u(h+96)):
    s=types[u(u(h+100)+i*32)]
    if re.search(sys.argv[2],s,re.I):print(s[1:-1].replace('/','.'))
   if d[h+4:h+7]!=b'041':break
   h+=u(h+32)
