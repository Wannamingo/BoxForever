"""Build small, checksummed edit recipes for pinned OPUS models, without bundling weights.
Run from the QA folder with Python, onnx and numpy. Input directory given as argv[1].
"""
from pathlib import Path
import hashlib,sys,struct,re
import onnx
from onnx import helper as h,TensorProto as T
root=Path(__file__).resolve().parents[2]/'android/app/src/main'
catalog=(root/'java/com/rfandango/haku_x/OpusCatalog.kt').read_text('utf8')
assets=root/'assets/opus'
def rewrite(model):
 g=model.graph
 key='model.shared.weight_merged_0'
 w=key+'_quantized'
 scale,zp=key+'_scale',key+'_zero_point'
 assert any(i.name==w and i.data_type==T.UINT8 for i in g.initializer)
 for t in list(g.initializer):
  if t.name==key:g.initializer.remove(t)
 assert g.node[-1].op_type=='If'
 for a in g.node[-1].attribute:
  nodes=[]; found=0
  for x in a.g.node:
   if x.op_type=='Transpose' and x.input[0] in (w,key):continue
   if x.op_type=='DequantizeLinear' and x.output[0]=='model.shared.weight_transposed':continue
   if x.name!='/lm_head/MatMul':
    nodes.append(x);continue
   assert x.op_type=='MatMul'
   found+=1
   def emit(op,inputs,outputs,**opts):
    nodes.append(h.make_node(op,inputs,outputs,name='BF6_'+op,**opts))
   emit('DynamicQuantizeLinear',[x.input[0]],['bfQ','bfScale','bfZ'])
   emit('MatMulInteger',['bfQ','bfW','bfZ',zp],['bfSum'])
   emit('Cast',['bfSum'],['bfFloat'],to=T.FLOAT)
   emit('Mul',['bfScale',scale],['bfFactor'])
   nodes.append(h.make_node('Mul',['bfFloat','bfFactor'],list(x.output),name='BF6_Output'))
  assert found==1
  del a.g.node[:];a.g.node.extend(nodes)
 g.node.insert(0,h.make_node('Transpose',[w],['bfW'],perm=[1,0],name='BF6_Transpose'))
 onnx.checker.check_model(model)
 return model.SerializeToString()
def recipe(before,after):
 # Match the graph up to the initializers. Remaining runs normally include
 # identical tensor data with a single removed float initializer.
 block=32
 index={}
 for delta in [0,len(before)-len(after)]:
  for i in range(1600000+delta,len(before),262144):index[before[i:i+block]]=i
 for i in range(0,min(len(before),1600000),8):
  index.setdefault(before[i:i+block],i)
 pieces=[]
 def literal(data):
  if data:pieces.append(struct.pack('>ii',-1,len(data))+data)
 pos=last=0
 while pos<len(after):
  offset=index.get(after[pos:pos+block])
  if offset is None and pos>1600000 and pos%16384==0:
   offset=before.find(after[pos:pos+256])
   if offset<0:offset=None
  if offset is None:pos+=1;continue
  literal(after[last:pos])
  n=0
  for unit in (1048576,4096,128,8,1):
   while pos+n+unit<=len(after) and before[offset+n:offset+n+unit]==after[pos+n:pos+n+unit]:n+=unit
  assert n>0
  pieces.append(struct.pack('>ii',offset,n))
  pos+=n;last=pos
 literal(after[last:])
 return hashlib.sha256(after).digest()+struct.pack('>ii',len(after),len(pieces))+b''.join(pieces)
if __name__=='__main__':
 for name,checksum in re.findall(r'OpusPack\("([^"]+)".*?"([0-9a-f]{64})"\),',catalog):
  f=Path(sys.argv[1])/name/'onnx/decoder_model_merged_quantized.onnx'
  before=f.read_bytes()
  assert hashlib.sha256(before).hexdigest()==checksum
  after=rewrite(onnx.load_model_from_string(before))
  delta=recipe(before,after)
  assert len(delta)<100000
  (assets/(name+'.int8')).write_bytes(delta)
  print(name,len(before),len(after),len(delta),hashlib.sha256(after).hexdigest(),flush=True)
