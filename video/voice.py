"""Speaks script.json. The sound sets the length of every scene."""
import json,sys,numpy as np,soundfile as sf
from kokoro_onnx import Kokoro
v=sys.argv[1] if len(sys.argv)>1 else 'af_heart'; k=Kokoro('model/kokoro.onnx','model/voices.bin'); lang='en-gb' if v[0]=='b' else 'en-us'
fix={'SSH':'S S H','PocketDev':'Pocket Dev'}
out=[];marks=[];sr=24000;t=0
def add(a):
    global t; out.append(a.astype('float32')); t+=len(a)/sr
add(np.zeros(int(.7*sr)))
import re
for name,text in json.load(open('../script.json')):
    start=t; lines=[]
    for s in re.split(r'(?<=[.?!]) ',text):
        said=s
        for a,b in fix.items(): said=said.replace(a,b)
        a,_=k.create(said,voice=v,speed=.97,lang=lang)
        b=t; add(a); lines.append([round(b,3),round(t,3),s]); add(np.zeros(int(.28*sr)))
    add(np.zeros(int((.45 if name!='end' else 2.0)*sr)))
    marks.append(dict(name=name,start=round(start,3),end=round(t,3),lines=lines))
sf.write('audio/voice.wav',np.concatenate(out),sr); json.dump(marks,open('audio/marks.json','w'),indent=1); print(v,round(t,1))
for m in marks: print(m['name'],m['start'],m['end'])
