"""A minimal, dependency-free reader/writer of ONNX files (protobuf wire format) - enough to look at a model's
graph and to swap operators for others, without the ``onnx`` package (which needs native extensions).

ModelProto: graph = field 7. GraphProto: node = 1, name = 2, initializer = 5, input = 11, output = 12,
value_info = 13. NodeProto: input = 1, output = 2, name = 3, op_type = 4, attribute = 5, domain = 7.
TensorProto: dims = 1, data_type = 2, name = 8.
"""
from __future__ import annotations

from collections import Counter


def read_varint(b: bytes, i: int) -> tuple[int, int]:
    shift = v = 0
    while True:
        c = b[i]
        i += 1
        v |= (c & 0x7F) << shift
        if not c & 0x80:
            return v, i
        shift += 7


def write_varint(v: int) -> bytes:
    out = bytearray()
    while True:
        c = v & 0x7F
        v >>= 7
        if v:
            out.append(c | 0x80)
        else:
            out.append(c)
            return bytes(out)


def fields(b: bytes):
    """Yields (field number, wire type, value) of one message; value: int, or bytes (wire 2 / 1 / 5 raw)."""
    i, n = 0, len(b)
    while i < n:
        key, i = read_varint(b, i)
        num, wt = key >> 3, key & 7
        if wt == 0:
            v, i = read_varint(b, i)
        elif wt == 2:
            ln, i = read_varint(b, i)
            v, i = b[i:i + ln], i + ln
        elif wt == 1:
            v, i = b[i:i + 8], i + 8
        elif wt == 5:
            v, i = b[i:i + 4], i + 4
        else:
            raise ValueError(f"wire type {wt}")
        yield num, wt, v


def enc(num: int, wt: int, v) -> bytes:
    key = write_varint((num << 3) | wt)
    if wt == 0:
        return key + write_varint(v)
    if wt == 2:
        return key + write_varint(len(v)) + v
    return key + v


def node_info(nb: bytes) -> dict:
    d = {"input": [], "output": [], "name": "", "op": "", "attrs": [], "domain": ""}
    for num, wt, v in fields(nb):
        if num == 1:
            d["input"].append(v.decode())
        elif num == 2:
            d["output"].append(v.decode())
        elif num == 3:
            d["name"] = v.decode()
        elif num == 4:
            d["op"] = v.decode()
        elif num == 5:
            d["attrs"].append(v)
        elif num == 7:
            d["domain"] = v.decode()
    return d


def graph_of(model: bytes) -> bytes:
    for num, wt, v in fields(model):
        if num == 7:
            return v
    raise ValueError("no graph")


def set_opset(model: bytes, version: int, domain: str = "") -> bytes:
    """A copy of ``model`` that declares operator set ``version`` for ``domain`` (the default ONNX domain)."""
    out = bytearray()
    done = False
    for num, wt, v in fields(model):
        if num == 8 and wt == 2:
            dom, ver, rest = "", None, []
            for n2, w2, v2 in fields(v):
                if n2 == 1:
                    dom = v2.decode()
                elif n2 == 2:
                    ver = v2
            if dom == domain and ver is not None:
                v = enc(1, 2, dom.encode()) + enc(2, 0, int(version))
                done = True
        out += enc(num, wt, v)
    if not done:
        raise ValueError("the model declares no operator set for this domain")
    return bytes(out)


def opsets(model: bytes) -> list[tuple[str, int]]:
    res = []
    for num, wt, v in fields(model):
        if num == 8 and wt == 2:
            dom, ver = "", 0
            for n2, w2, v2 in fields(v):
                if n2 == 1:
                    dom = v2.decode()
                elif n2 == 2:
                    ver = v2
            res.append((dom, ver))
    return res


def summarize(model: bytes) -> dict:
    g = graph_of(model)
    ops, inits, nodes = Counter(), [], []
    for num, wt, v in fields(g):
        if num == 1:
            nd = node_info(v)
            ops[nd["op"]] += 1
            nodes.append(nd)
        elif num == 5:
            name, dtype, dims = "", 0, []
            for n2, w2, v2 in fields(v):
                if n2 == 8:
                    name = v2.decode()
                elif n2 == 2:
                    dtype = v2
                elif n2 == 1:
                    dims.append(v2)
            inits.append((name, dtype, dims))
    return {"ops": dict(ops), "nodes": nodes, "initializers": inits}


if __name__ == "__main__":
    import sys

    s = summarize(open(sys.argv[1], "rb").read())
    print("ops:", s["ops"])
    print("initializers:", len(s["initializers"]))
    for nd in s["nodes"][: int(sys.argv[2]) if len(sys.argv) > 2 else 30]:
        print(f"{nd['op']:12} {nd['name'][:34]:34} in={nd['input']} out={nd['output']}")
