"""Makes the models in android/app/src/main/assets/text from the official PP-OCRv5 ones (Apache License 2.0).

  https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx          -> detector.tflite
  https://huggingface.co/PaddlePaddle/eslav_PP-OCRv5_mobile_rec_onnx    -> reader.tflite, letters.txt

  python3 build_text_models.py fix <inference.onnx> <fixed.onnx> <height> <width>    960 960 or 48 640
  onnx2tf -i <fixed.onnx> -o <folder> -n
  python3 build_text_models.py plain <folder>/<name>_float32.tflite <detector.tflite>
  python3 build_text_models.py half <plain.tflite> <reader.tflite>                   only for the reader

letters.txt is PostProcess.character_dict of the reader's inference.yml, one letter a line.
Needs: tensorflow 2.19, onnx2tf 2.4, onnx, onnxsim, numpy 1.26.
"""
import sys

import numpy as np


def fix(src, dst, height, width):
    """Gives the input a fixed size."""
    import onnx
    from onnxsim import simplify

    model = onnx.load(src)
    model.ir_version = 8
    model, ok = simplify(model, overwrite_input_shapes={"x": [1, 3, int(height), int(width)]})
    assert ok
    onnx.save(model, dst)


def edit(src, dst, change):
    import flatbuffers
    from tensorflow.lite.python import schema_py_generated as S

    model = S.ModelT.InitFromObj(S.Model.GetRootAsModel(open(src, "rb").read(), 0))
    change(S, model, model.subgraphs[0])
    out = flatbuffers.Builder(1 << 20)
    out.Finish(model.Pack(out), b"TFL3")
    open(dst, "wb").write(out.Output())


def add_code(S, model, code, version=1):
    entry = S.OperatorCodeT()
    entry.builtinCode = entry.deprecatedBuiltinCode = code
    entry.version = version
    model.operatorCodes.append(entry)
    return len(model.operatorCodes) - 1


def add_tensor(S, model, graph, name, shape, kind, data=None):
    tensor = S.TensorT()
    tensor.name, tensor.shape, tensor.type, tensor.buffer = name, shape, kind, 0
    if data is not None:
        buffer = S.BufferT()
        buffer.data = np.frombuffer(data.tobytes(), np.uint8)
        model.buffers.append(buffer)
        tensor.buffer = len(model.buffers) - 1
    graph.tensors.append(tensor)
    return len(graph.tensors) - 1


def operator(S, code, inputs, outputs):
    out = S.OperatorT()
    out.opcodeIndex, out.inputs, out.outputs = code, np.int32(inputs), np.int32(outputs)
    return out


def plain(S, model, graph):
    """Replaces RELU_0_TO_1, which TensorFlow Lite 2.16 cannot speed up, by RELU and MINIMUM."""
    relu, minimum = add_code(S, model, S.BuiltinOperator.RELU), add_code(S, model, S.BuiltinOperator.MINIMUM)
    one = add_tensor(S, model, graph, b"one", np.int32([1]), S.TensorType.FLOAT32, np.float32([1]))
    operators = []
    for old in graph.operators:
        if model.operatorCodes[old.opcodeIndex].builtinCode != S.BuiltinOperator.RELU_0_TO_1:
            operators.append(old)
            continue
        result = graph.tensors[old.outputs[0]]
        between = add_tensor(S, model, graph, result.name + b"_relu", result.shape, result.type)
        least = operator(S, minimum, [between, one], old.outputs)
        least.builtinOptionsType = S.BuiltinOptions.MaximumMinimumOptions
        least.builtinOptions = S.MaximumMinimumOptionsT()
        operators += [operator(S, relu, old.inputs, [between]), least]
    graph.operators = operators


def half(S, model, graph):
    """Stores the large weights as float16. The detector would become slower by that."""
    kinds = {S.BuiltinOperator.CONV_2D, S.BuiltinOperator.DEPTHWISE_CONV_2D, S.BuiltinOperator.FULLY_CONNECTED}
    unpack = add_code(S, model, S.BuiltinOperator.DEQUANTIZE, 3)
    unpacking, done = [], set()
    for i in sorted({o.inputs[1] for o in graph.operators if model.operatorCodes[o.opcodeIndex].builtinCode in kinds}):
        tensor = graph.tensors[i]
        data = model.buffers[tensor.buffer].data
        if tensor.type != S.TensorType.FLOAT32 or data is None or len(data) < 1024:
            continue
        small = np.frombuffer(bytes(data), np.float32).astype(np.float16)
        packed = add_tensor(S, model, graph, tensor.name + b"_half", tensor.shape, S.TensorType.FLOAT16, small)
        done.add(tensor.buffer)
        tensor.buffer = 0
        unpacking.append(operator(S, unpack, [packed], [i]))
    for buffer in done:
        model.buffers[buffer].data = None
    graph.operators = unpacking + graph.operators


if __name__ == "__main__":
    step, *rest = sys.argv[1:]
    if step == "fix":
        fix(*rest)
    else:
        edit(*rest, {"plain": plain, "half": half}[step])
