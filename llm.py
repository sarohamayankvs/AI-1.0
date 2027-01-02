import json
import os
import urllib.request
from datetime import datetime
import ollama

OLLAMA_MODEL = "qwen2.5:3b"
ollama_client = ollama.Client(timeout=20.0)

# Optional backup cloud keys for PC (used only if Ollama is closed)
GROQ_KEYS = [
    k for k in [os.getenv("GROQ_KEY_1", "YOUR_GROQ_KEY_1"), os.getenv("GROQ_KEY_2", "YOUR_GROQ_KEY_2")]
    if k
]
GEMINI_KEYS = [
    k for k in [os.getenv("GEMINI_KEY_1", "YOUR_GEMINI_KEY_1")]
    if k
]
GROQ_MODELS = ["llama-3.3-70b-versatile", "llama-3.1-8b-instant"]

GEMINI_MODEL = "gemini-3.5-flash-lite"
GEMINI_INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1beta/interactions"

SYSTEM_PROMPT = """You are JARVIS, Mr. Mayank's AI assistant.
Reply ONLY with valid JSON using ONE of these formats:

1. Open an app:
{"type": "action", "tool": "open_app", "args": {"app_name": "notepad"}}

2. Open an app and write/search/play inside it (action_type: "search", "type_text", "play_media", or "press_shortcut"):
{"type": "action", "tool": "do_in_app", "args": {"app_name": "notepad", "action_type": "type_text", "target_text": "hello world"}}

3. Play YouTube:
{"type": "action", "tool": "play_youtube", "args": {"topic": "Kesariya song"}}

4. Send WhatsApp message:
{"type": "action", "tool": "send_whatsapp", "args": {"contact_name": "Mom", "message": "Hello"}}

5. Call someone:
{"type": "action", "tool": "make_call", "args": {"contact_name": "Mom"}}

6. Normal chat reply (ONLY when no action is asked):
{"type": "speech", "reply": "Your short reply here."}
"""

chat_history = [{"role": "system", "content": SYSTEM_PROMPT}]


def _clean_secret(value: str) -> str:
    return (value or "").strip().replace("\r", "").replace("\n", "")


def is_ollama_running() -> bool:
    try:
        ollama_client.list()
        return True
    except Exception:
        return False


def warmup():
    if is_ollama_running():
        print("Loading Qwen brain into memory...")
        try:
            ollama_client.chat(
                model=OLLAMA_MODEL,
                messages=[{"role": "user", "content": "hi"}],
                options={"num_ctx": 1024},
                keep_alive="30m",
            )
            print("Qwen brain loaded and ready!")
        except Exception as e:
            print("Warmup warning:", e)


def _call_groq(api_key: str, model: str, messages: list) -> str:
    clean_key = _clean_secret(api_key)
    if not clean_key:
        raise ValueError("Empty Groq API key")

    req = urllib.request.Request(
        "https://api.groq.com/openai/v1/chat/completions",
        data=json.dumps({
            "model": model,
            "messages": messages,
            "response_format": {"type": "json_object"},
            "temperature": 0.1,
        }).encode("utf-8"),
        headers={
            "Authorization": f"Bearer {clean_key}",
            "Content-Type": "application/json",
        },
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        return (
            json.loads(resp.read().decode("utf-8"))["choices"][0]["message"]["content"]
            .strip()
        )


def _extract_interaction_text(data: dict) -> str:
    # Current Interactions API schema uses `steps`
    for step in reversed(data.get("steps", [])):
        if step.get("type") in ("model_output", "text") and step.get("text"):
            return step["text"].strip()
        content = step.get("content")
        if isinstance(content, list):
            for part in reversed(content):
                if isinstance(part, dict) and part.get("text"):
                    return part["text"].strip()

    # Fallback check for compatibility if an older payload shape is returned
    for item in reversed(data.get("outputs", [])):
        if item.get("type") == "text" and item.get("text"):
            return item["text"].strip()

    if isinstance(data.get("output_text"), str) and data["output_text"].strip():
        return data["output_text"].strip()

    raise ValueError(f"Unexpected Interactions response format: {data}")


def _call_gemini(api_key: str, messages: list) -> str:
    clean_key = _clean_secret(api_key)
    if not clean_key:
        raise ValueError("Empty Gemini API key")

    system_parts = [m["content"] for m in messages if m.get("role") == "system"]
    conversation_lines = [
        f"{m['role'].upper()}: {m['content']}"
        for m in messages
        if m.get("role") != "system"
    ]

    payload = {
        "model": GEMINI_MODEL,
        "input": "\n".join(conversation_lines),
        "store": False,
        "response_format": {"type": "text", "mime_type": "application/json"},
    }
    if system_parts:
        payload["system_instruction"] = "\n".join(system_parts)

    req = urllib.request.Request(
        GEMINI_INTERACTIONS_URL,
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "x-goog-api-key": clean_key,
            "Content-Type": "application/json",
        },
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    return _extract_interaction_text(data)


def _offline_fallback(user_text: str) -> dict:
    """Instant offline fallback if Ollama and all cloud API keys are unavailable."""
    t = user_text.lower().strip()
    if "time" in t:
        return {
            "type": "speech",
            "reply": f"The current time is {datetime.now().strftime('%I:%M %p')}, Mr. Mayank.",
        }
    if "date" in t or "today" in t:
        return {
            "type": "speech",
            "reply": f"Today is {datetime.now().strftime('%A, %B %d, %Y')}.",
        }
    if t.startswith("open "):
        app = t.replace("open ", "", 1).strip()
        return {"type": "action", "tool": "open_app", "args": {"app_name": app}}
    if "youtube" in t or t.startswith("play "):
        topic = (
            t.replace("play", "")
            .replace("on youtube", "")
            .replace("youtube", "")
            .strip()
        )
        return {"type": "action", "tool": "play_youtube", "args": {"topic": topic or "music"}}
    if t.startswith("call "):
        contact = t.replace("call ", "", 1).strip()
        return {"type": "action", "tool": "make_call", "args": {"contact_name": contact}}
    return {
        "type": "speech",
        "reply": "My cloud brains are offline right now, Mr. Mayank, but I can still open apps, play YouTube, make calls, or tell the time.",
    }


def think(user_text: str) -> dict:
    chat_history.append({"role": "user", "content": user_text})
    if len(chat_history) > 7:
        del chat_history[1:-6]

    raw_content = None

    # 1. Local Ollama
    if is_ollama_running():
        try:
            res = ollama_client.chat(
                model=OLLAMA_MODEL,
                messages=chat_history,
                format="json",
                keep_alive="30m",
                options={"num_ctx": 1024, "temperature": 0.1},
            )
            raw_content = res["message"]["content"].strip()
        except Exception as e:
            print("Ollama error, failing over:", e)

    # 2. Groq Keys + Llama Model Fallback
    if not raw_content:
        for model in GROQ_MODELS:
            for key in GROQ_KEYS:
                clean_key = _clean_secret(key)
                if not clean_key or clean_key.startswith("YOUR_"):
                    continue
                try:
                    raw_content = _call_groq(clean_key, model, chat_history)
                    break
                except Exception:
                    continue
            if raw_content:
                break

    # 3. Gemini Keys Fallback (Interactions API)
    if not raw_content:
        for key in GEMINI_KEYS:
            clean_key = _clean_secret(key)
            if not clean_key or clean_key.startswith("YOUR_"):
                continue
            try:
                raw_content = _call_gemini(clean_key, chat_history)
                break
            except Exception:
                continue

    # 4. Offline Local Fallback
    if not raw_content:
        return _offline_fallback(user_text)

    try:
        clean_json = raw_content.replace("```json", "").replace("```", "").strip()
        decision = json.loads(clean_json)
        if decision.get("type") == "speech":
            chat_history.append({"role": "assistant", "content": decision.get("reply", "")})
        return decision
    except Exception:
        return _offline_fallback(user_text)
