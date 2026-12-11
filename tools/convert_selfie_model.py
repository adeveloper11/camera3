"""Replace MediaPipe's custom Convolution2DTransposeBias op with the builtin TRANSPOSE_CONV
(stride 2, SAME padding, with bias) so the model runs on the stock TFLite/LiteRT runtime."""
import sys, numpy as np, flatbuffers
from ai_edge_litert import schema_py_generated as S

src, dst = sys.argv[1], sys.argv[2]
m = S.ModelT.InitFromObj(S.Model.GetRootAsModel(open(src, "rb").read(), 0))
g = m.subgraphs[0]

def const_value(tensor_idx):
    """Value of a tensor that is either a constant or the output of a DEQUANTIZE of a constant."""
    t = g.tensors[tensor_idx]
    if t.buffer and m.buffers[t.buffer].data is not None and len(m.buffers[t.buffer].data):
        return t, np.frombuffer(bytes(m.buffers[t.buffer].data), dtype=np.float32).reshape(t.shape)
    for op in g.operators:
        if list(op.outputs) == [tensor_idx] and m.operatorCodes[op.opcodeIndex].builtinCode == S.BuiltinOperator.DEQUANTIZE:
            st = g.tensors[op.inputs[0]]
            raw = bytes(m.buffers[st.buffer].data)
            dt = {S.TensorType.FLOAT16: np.float16, S.TensorType.FLOAT32: np.float32}[st.type]
            return st, np.frombuffer(raw, dtype=dt).astype(np.float32).reshape(st.shape)
    raise RuntimeError(f"tensor {tensor_idx} is not constant")

def add_const(name, arr, ttype):
    buf = S.BufferT(); buf.data = np.frombuffer(arr.tobytes(), dtype=np.uint8)
    m.buffers.append(buf)
    t = S.TensorT(); t.shape = list(arr.shape); t.type = ttype; t.buffer = len(m.buffers) - 1; t.name = name.encode()
    g.tensors.append(t)
    return len(g.tensors) - 1

custom_idx = [i for i, c in enumerate(m.operatorCodes) if c.customCode == b"Convolution2DTransposeBias"]
assert len(custom_idx) == 1
tc = S.OperatorCodeT(); tc.builtinCode = S.BuiltinOperator.TRANSPOSE_CONV
tc.deprecatedBuiltinCode = S.BuiltinOperator.TRANSPOSE_CONV; tc.version = 3   # v3 = bias input
m.operatorCodes.append(tc); tc_idx = len(m.operatorCodes) - 1

n = 0
for op in g.operators:
    if op.opcodeIndex != custom_idx[0]:
        continue
    pad, sw, sh = np.frombuffer(bytes(op.customOptions), dtype=np.int32)[:3]
    assert pad == 1, f"expected SAME padding, got {pad}"          # TfLitePadding: 1 = SAME
    x, w, b = op.inputs
    _, wv = const_value(w); _, bv = const_value(b)
    out_shape = np.array(g.tensors[op.outputs[0]].shape, dtype=np.int32)
    i_shape = add_const(f"tc_output_shape_{n}", out_shape, S.TensorType.INT32)
    i_w = add_const(f"tc_weights_{n}", np.ascontiguousarray(wv, np.float32), S.TensorType.FLOAT32)
    i_b = add_const(f"tc_bias_{n}", np.ascontiguousarray(bv, np.float32), S.TensorType.FLOAT32)
    opts = S.TransposeConvOptionsT(); opts.padding = S.Padding.SAME; opts.strideW = int(sw); opts.strideH = int(sh)
    opts.fusedActivationFunction = S.ActivationFunctionType.NONE
    op.opcodeIndex = tc_idx
    op.inputs = [i_shape, i_w, x, i_b]
    op.builtinOptionsType = S.BuiltinOptions.TransposeConvOptions; op.builtinOptions = opts
    op.customOptions = None
    n += 1

# drop the now-unused custom op code entry so the stock runtime never sees it
ci = custom_idx[0]
del m.operatorCodes[ci]
for op in g.operators:
    assert op.opcodeIndex != ci
    if op.opcodeIndex > ci:
        op.opcodeIndex -= 1
b = flatbuffers.Builder(1024)
b.Finish(m.Pack(b), file_identifier=b"TFL3")
open(dst, "wb").write(b.Output())
print(f"replaced {n} op(s) -> {dst}")
