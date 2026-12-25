"""Local MiniLM inference. No query logging or remote calls."""
import json
import os
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

root = Path(__file__).parent
tokenizer = Tokenizer.from_file(str(root / "tokenizer.json"))
tokenizer.enable_padding(pad_id=1, pad_token="<pad>")
tokenizer.enable_truncation(max_length=64)
options = ort.SessionOptions()
options.intra_op_num_threads = 2
ort.disable_telemetry_events()
model = ort.InferenceSession(str(root / "model_quint8_avx2.onnx"), options)


def load_index():
    path = os.environ.get("CATALOG_VECTORS")
    if not path:
        return {}
    with open(path, encoding="utf-8") as source:
        return {name: np.asarray(vector, dtype=np.float32)
                for name, vector in map(json.loads, source) if len(vector) == 384}


catalog = load_index()


def embed(texts):
    missing = list(dict.fromkeys(t for t in texts if t not in catalog))
    computed = dict(zip(missing, infer(missing))) if missing else {}
    return [computed[t] if t in computed else catalog[t].tolist() for t in texts]


def infer(texts):
    tokens = tokenizer.encode_batch(texts)
    ids = np.asarray([t.ids for t in tokens], dtype=np.int64)
    mask = np.asarray([t.attention_mask for t in tokens], dtype=np.int64)
    hidden = model.run(None, dict(input_ids=ids, attention_mask=mask,
                                  token_type_ids=np.zeros_like(ids)))[0]
    vectors = (hidden * mask[:, :, None]).sum(axis=1)
    return (vectors / np.linalg.norm(vectors, axis=1, keepdims=True)).tolist()


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        size = int(self.headers.get("Content-Length", "0"))
        if self.path != "/embed" or not 0 < size <= 65536:
            return self.send_error(400)
        try:
            texts = json.loads(self.rfile.read(size))
            if not isinstance(texts, list) or not 1 <= len(texts) <= 32 or not all(isinstance(t,str) for t in texts):
                return self.send_error(400)
            data = json.dumps(embed(texts)).encode()
        except (ValueError, TypeError):
            return self.send_error(400)
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    HTTPServer(("127.0.0.1", 8765), Handler).serve_forever()
