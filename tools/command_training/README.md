# Offline command training & Continual RAG assets

This training pipeline builds the offline ML models, bilingual lexicon, SVD dense semantic embedder, and curated RAG knowledge base used directly by Task AI on Android (zero LLM, zero API key required).

With Python 3.11+ (`uv` or `pip`), run from this directory:

```sh
python -m pip install -r requirements.txt
python lexicon_data.py
python build_rag_kb.py
python build_dataset.py
python train.py
python prepare_embedder.py
```

Outputs exported to `../../app/src/main/assets/ai/`:
- `intent_model.json`: Word (1–3) + Char (3–5) TF-IDF + Logistic Regression weights for 14 intents.
- `lexicon.json`: Hinglish/Hindi/English normalizer, slang, and concept synonyms.
- `svd_embedder.json` + `svd_embedder.bin`: 128-dim dense bilingual SVD projection.
- `rag_kb.json` + `rag_kb_minilm.bin`: Bilingual offline RAG cards + precomputed 384-dim MiniLM vectors.
- `embedder/model_quantized.onnx` + `embedder/unigram_vocab.tsv`: Quantized Multilingual MiniLM-L12-v2 ONNX encoder.
