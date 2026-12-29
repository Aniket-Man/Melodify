"""Export the MMAction2 K400 SlowOnly R50 3-stage checkpoint, without importing torch."""
import collections, hashlib, io, pickle, sys, zipfile
from pathlib import Path
import onnx
from onnx import helper as h, TensorProto as T

source = Path(sys.argv[1])
if hashlib.sha256(source.read_bytes()).hexdigest() != '7f498b55d56c27a53e4dd372311089df140c0b98a7bc97700b02f9e70dc00d80':
    raise ValueError('unexpected PoseC3D checkpoint')
archive = zipfile.ZipFile(source)

class Reader(pickle.Unpickler):
    def persistent_load(self, pid):
        return archive.read('archive/data/' + pid[2])

    def find_class(self, module, name):
        return {('collections','OrderedDict'): collections.OrderedDict,
                ('torch','LongStorage'): int, ('torch','FloatStorage'): float,
                ('torch._utils','_rebuild_tensor_v2'): tensor}[module,name]

def tensor(raw, offset, shape, strides, *unused):
    if offset: raise ValueError('nonzero offset')
    return shape, raw

state = Reader(io.BytesIO(archive.read('archive/data.pkl'))).load()['state_dict']
nodes, weights = [], []
def weight(key):
    dims, data = state[key]
    weights.append(h.make_tensor(key,T.FLOAT,dims,data,raw=True))
    return key

def op(kind, *inputs, **attrs):
    y = 'v' + str(len(nodes))
    nodes.append(h.make_node(kind,list(inputs),[y],**attrs))
    return y

def conv(x, name, t=1, s=1, activate=True):
    key = 'backbone.' + name + '.'
    w = weight(key+'conv.weight')
    pad = [k//2 for k in state[w][0][2:]]
    y = op('Conv',x,w,strides=[t,s,s],pads=pad+pad)
    y = op('BatchNormalization',y,*(weight(key+'bn.'+suffix) for suffix in
        ('weight','bias','running_mean','running_var')),epsilon=1e-5)
    return op('Relu',y) if activate else y

x = conv('poses','conv1')
x = op('MaxPool',x,kernel_shape=[1,3,3],pads=[0,1,1,0,1,1],strides=[1,1,1])
for layer, blocks in enumerate((3,4,6),1):
    for block in range(blocks):
        key = f'layer{layer}.{block}.'
        t, s = (2 if layer==3 and block==0 else 1), (2 if block==0 else 1)
        skip = conv(x,key+'downsample',t,s,False) if block==0 else x
        y = conv(x,key+'conv1')
        y = conv(y,key+'conv2',t,s)
        x = op('Relu',op('Add',skip,conv(y,key+'conv3',activate=False)))
x = op('Flatten',op('GlobalAveragePool',x))
x = op('Gemm',x,weight('cls_head.fc_cls.weight'),weight('cls_head.fc_cls.bias'),transB=1)
x = op('Softmax',x,axis=1)
graph = h.make_graph(nodes,'posec3d-k400',[h.make_tensor_value_info('poses',T.FLOAT,[1,17,48,64,64])],
    [h.make_tensor_value_info(x,T.FLOAT,[1,400])],weights)
model = h.make_model(graph,opset_imports=[h.make_opsetid('',17)],ir_version=9)
onnx.checker.check_model(model)
Path(sys.argv[2]).write_bytes(model.SerializeToString(deterministic=True))

# Package only graph metadata. Gradle fills tensor slots from the verified archive.
import base64, gzip
blob = Path(sys.argv[2]).read_bytes()
entries = {archive.read(k): k for k in archive.namelist() if k.startswith('archive/data/')}
metadata, offset = bytearray(), 0
for w in weights:
    chunk = w.SerializeToString(deterministic=True)
    i = blob.index(chunk,offset)+chunk.index(w.raw_data)
    data = blob[offset:i]
    metadata.extend(len(data).to_bytes(4,'big')+data+entries[w.raw_data].encode()+b'\n')
    offset = i+len(w.raw_data)
metadata.extend((len(blob)-offset).to_bytes(4,'big')+blob[offset:])
Path(sys.argv[3]).write_text(base64.encodebytes(gzip.compress(bytes(metadata),mtime=0)).decode())
