"""Dependency-free ONNX graph metadata inspection for the private GCDRNet candidate.

The project has no `onnx` Python package and the acquisition exception forbids
installing another dependency. This reader decodes only the protobuf fields needed
for provenance and contract review: IR/opset, producer, tensor ports and the full
operator inventory (including nested graph attributes). It never executes a graph.

Run `python -B validation/providers/inspect_gcdrnet_onnx.py --self-test` to exercise
the small wire decoder, then pass one or more graph paths.
"""

from __future__ import annotations

import argparse
import hashlib
import json
from collections import Counter
from pathlib import Path

# Protobuf wire types used by ONNX.
VARINT, FIXED64, LENGTH, FIXED32 = 0, 1, 2, 5


class ProtoError(ValueError):
    """A malformed or structurally unexpected protobuf field."""


def varint(data: bytes, offset: int) -> tuple[int, int]:
    value = 0
    shift = 0
    while True:
        if offset >= len(data):
            raise ProtoError("truncated varint")
        byte = data[offset]
        offset += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return value, offset
        shift += 7
        if shift > 63:
            raise ProtoError("varint is too long")


def fields(data: bytes):
    """Yield (field_number, wire_type, payload) with length-delimited payloads as bytes."""
    offset = 0
    while offset < len(data):
        key, offset = varint(data, offset)
        number, wire = key >> 3, key & 7
        if number == 0:
            raise ProtoError("field number zero")
        if wire == VARINT:
            value, offset = varint(data, offset)
            yield number, wire, value
        elif wire == LENGTH:
            length, offset = varint(data, offset)
            end = offset + length
            if end > len(data):
                raise ProtoError("truncated length-delimited field")
            yield number, wire, data[offset:end]
            offset = end
        elif wire == FIXED64:
            if offset + 8 > len(data):
                raise ProtoError("truncated fixed64")
            yield number, wire, data[offset : offset + 8]
            offset += 8
        elif wire == FIXED32:
            if offset + 4 > len(data):
                raise ProtoError("truncated fixed32")
            yield number, wire, data[offset : offset + 4]
            offset += 4
        else:
            raise ProtoError(f"unsupported wire type {wire}")


def text(payload: bytes) -> str:
    try:
        return payload.decode("utf-8")
    except UnicodeDecodeError as failure:
        raise ProtoError("invalid UTF-8 in a string field") from failure


def string_entry(data: bytes) -> tuple[str, str]:
    key = value = ""
    for number, wire, payload in fields(data):
        if wire != LENGTH:
            raise ProtoError("string entry field is not length-delimited")
        if number == 1:
            key = text(payload)
        elif number == 2:
            value = text(payload)
    return key, value


def tensor_shape(data: bytes) -> list[object]:
    dimensions: list[object] = []
    for number, wire, payload in fields(data):
        if number != 1 or wire != LENGTH:
            continue
        size: int | None = None
        name = ""
        for inner, inner_wire, inner_payload in fields(payload):
            if inner == 1 and inner_wire == VARINT:
                size = int(inner_payload)
            elif inner == 2 and inner_wire == LENGTH:
                name = text(inner_payload)
        if name:
            dimensions.append(name)
        elif size is not None:
            dimensions.append(size)
        else:
            dimensions.append("?")
    return dimensions


def tensor_type(data: bytes) -> dict[str, object] | None:
    result: dict[str, object] = {}
    for number, wire, payload in fields(data):
        if number == 1 and wire == VARINT:
            result["elem_type"] = int(payload)
        elif number == 2 and wire == LENGTH:
            result["shape"] = tensor_shape(payload)
    return result or None


def value_info(data: bytes) -> dict[str, object]:
    result: dict[str, object] = {"name": "", "type": None}
    for number, wire, payload in fields(data):
        if number == 1 and wire == LENGTH:
            result["name"] = text(payload)
        elif number == 2 and wire == LENGTH:
            for inner, inner_wire, inner_payload in fields(payload):
                if inner == 1 and inner_wire == LENGTH:
                    result["type"] = tensor_type(inner_payload)
    return result


def graph_attribute_nodes(data: bytes) -> list[dict[str, object]]:
    """Return nodes from a nested GraphProto attribute, if any."""
    nodes = []
    for number, wire, payload in fields(data):
        if number == 1 and wire == LENGTH:
            nodes.append(node(payload))
    return nodes


def node(data: bytes) -> dict[str, object]:
    result: dict[str, object] = {
        "name": "",
        "op_type": "",
        "domain": "",
        "inputs": [],
        "outputs": [],
        "subgraph_nodes": [],
    }
    for number, wire, payload in fields(data):
        if wire != LENGTH:
            continue
        if number == 1:
            result["inputs"].append(text(payload))
        elif number == 2:
            result["outputs"].append(text(payload))
        elif number == 3:
            result["name"] = text(payload)
        elif number == 4:
            result["op_type"] = text(payload)
        elif number == 7:
            result["domain"] = text(payload)
        elif number == 5:
            for inner, inner_wire, inner_payload in fields(payload):
                if inner in (6, 11) and inner_wire == LENGTH:
                    result["subgraph_nodes"].extend(graph_attribute_nodes(inner_payload))
    return result


def operator_set(data: bytes) -> dict[str, object]:
    result: dict[str, object] = {"domain": "", "version": 0}
    for number, wire, payload in fields(data):
        if number == 1 and wire == LENGTH:
            result["domain"] = text(payload)
        elif number == 2 and wire == VARINT:
            result["version"] = int(payload)
    return result


def model(data: bytes) -> dict[str, object]:
    result: dict[str, object] = {
        "ir_version": None,
        "producer_name": "",
        "producer_version": "",
        "domain": "",
        "model_version": None,
        "opsets": [],
        "metadata": {},
        "graph_name": "",
        "inputs": [],
        "outputs": [],
        "initializers": [],
        "nodes": [],
    }
    for number, wire, payload in fields(data):
        if number == 1 and wire == VARINT:
            result["ir_version"] = int(payload)
        elif number == 2 and wire == LENGTH:
            result["producer_name"] = text(payload)
        elif number == 3 and wire == LENGTH:
            result["producer_version"] = text(payload)
        elif number == 4 and wire == LENGTH:
            result["domain"] = text(payload)
        elif number == 5 and wire == VARINT:
            result["model_version"] = int(payload)
        elif number == 8 and wire == LENGTH:
            result["opsets"].append(operator_set(payload))
        elif number == 14 and wire == LENGTH:
            key, value = string_entry(payload)
            result["metadata"][key] = value
        elif number == 7 and wire == LENGTH:
            for inner, inner_wire, inner_payload in fields(payload):
                if inner_wire != LENGTH:
                    continue
                if inner == 1:
                    result["nodes"].append(node(inner_payload))
                elif inner == 2:
                    result["graph_name"] = text(inner_payload)
                elif inner == 5:
                    initializer = value_info(inner_payload)
                    result["initializers"].append(initializer["name"])
                elif inner == 11:
                    result["inputs"].append(value_info(inner_payload))
                elif inner == 12:
                    result["outputs"].append(value_info(inner_payload))
    return result


def flatten_nodes(nodes) -> list[dict[str, object]]:
    flat = []
    for item in nodes:
        flat.append(item)
        flat.extend(flatten_nodes(item["subgraph_nodes"]))
    return flat


def inspect(path: Path) -> dict[str, object]:
    data = path.read_bytes()
    parsed = model(data)
    flat = flatten_nodes(parsed["nodes"])
    operators = Counter(
        f"{item['domain']}::{item['op_type']}" if item["domain"] else item["op_type"]
        for item in flat
    )
    input_names = {item["name"] for item in parsed["inputs"]}
    initializers = set(parsed["initializers"])
    return {
        "file": path.name,
        "bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "git_blob_sha1": hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest(),
        "ir_version": parsed["ir_version"],
        "producer_name": parsed["producer_name"],
        "producer_version": parsed["producer_version"],
        "domain": parsed["domain"],
        "model_version": parsed["model_version"],
        "graph_name": parsed["graph_name"],
        "opsets": parsed["opsets"],
        "metadata": parsed["metadata"],
        "inputs": parsed["inputs"],
        "outputs": parsed["outputs"],
        "initializer_count": len(parsed["initializers"]),
        "initializer_inputs": sorted(input_names & initializers),
        "operator_count": len(flat),
        "operators": dict(sorted(operators.items())),
        "non_default_domains": sorted({item["domain"] for item in flat if item["domain"]}),
        "nodes": flat,
    }


def self_test() -> None:
    # Hand-encode a minimal ModelProto: ir_version=9, producer="t", one graph with
    # one input [1,"n",3], one output, and a Conv node in the com.example domain.
    def wire_varint(number: int, value: int) -> bytes:
        out = bytearray()
        key = (number << 3) | VARINT
        while True:
            byte = key & 0x7F
            key >>= 7
            out.append(byte | (0x80 if key else 0))
            if not key:
                break
        while True:
            byte = value & 0x7F
            value >>= 7
            out.append(byte | (0x80 if value else 0))
            if not value:
                break
        return bytes(out)

    def wire_bytes(number: int, value: bytes) -> bytes:
        out = bytearray()
        key = (number << 3) | LENGTH
        while True:
            byte = key & 0x7F
            key >>= 7
            out.append(byte | (0x80 if key else 0))
            if not key:
                break
        length = len(value)
        while True:
            byte = length & 0x7F
            length >>= 7
            out.append(byte | (0x80 if length else 0))
            if not length:
                break
        return bytes(out) + value

    dim = wire_varint(1, 1)
    shape = wire_bytes(1, dim) + wire_bytes(1, wire_bytes(2, b"n")) + wire_bytes(1, wire_varint(1, 3))
    tensor = wire_varint(1, 1) + wire_bytes(2, shape)
    port = wire_bytes(1, b"x") + wire_bytes(2, wire_bytes(1, tensor))
    graph = wire_bytes(11, port) + wire_bytes(12, port) + wire_bytes(
        1, wire_bytes(4, b"Conv") + wire_bytes(7, b"com.example")
    )
    proto = wire_varint(1, 9) + wire_bytes(2, b"t") + wire_bytes(8, wire_varint(2, 17)) + wire_bytes(7, graph)
    parsed = model(proto)
    assert parsed["ir_version"] == 9
    assert parsed["producer_name"] == "t"
    assert parsed["opsets"] == [{"domain": "", "version": 17}]
    assert parsed["graph_name"] == ""
    assert parsed["inputs"][0]["type"]["shape"] == [1, "n", 3]
    assert flatten_nodes(parsed["nodes"])[0]["op_type"] == "Conv"
    assert flatten_nodes(parsed["nodes"])[0]["domain"] == "com.example"
    print("self-test OK")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("graphs", nargs="*", type=Path)
    parser.add_argument("--output", type=Path, help="Write the full private report here")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    if not args.graphs:
        parser.error("pass at least one graph or --self-test")
    reports = [inspect(path) for path in args.graphs]
    serialized = json.dumps(reports, indent=2)
    if args.output:
        args.output.write_text(serialized + "\n", encoding="utf-8")
        summary = [
            {
                key: report[key]
                for key in (
                    "file",
                    "bytes",
                    "sha256",
                    "ir_version",
                    "producer_name",
                    "producer_version",
                    "opsets",
                    "inputs",
                    "outputs",
                    "operator_count",
                    "operators",
                    "non_default_domains",
                )
            }
            for report in reports
        ]
        print(json.dumps(summary, indent=2))
    else:
        print(serialized)


if __name__ == "__main__":
    main()
