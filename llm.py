import os
import json
import urllib.request
from datetime import datetime
import ollama

OLLAMA_MODEL = "qwen2.5:3b"
ollama_client = ollama.Client(timeout=20.0)

# Optional backup cloud keys for PC (used only if Ollama is closed)
GROQ_KEYS = ["YOUR_GROQ_KEY_1", "YOUR_GROQ_KEY_2"]
GEMINI_KEYS = ["YOUR_GEMINI_KEY_1"]
GROQ_MODELS = ["llama-3.3-70b-versatile", "llama-3.1-8b-instant"]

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
    req = urllib.request.Request(
        "https://api.groq.com/openai/v1/chat/completions",
        data=json.dumps({
            "model": model,
            "messages": messages,
            "response_format": {"type": "json_object"},
            "temperature": 0.1
        }).encode("utf-8"),
        headers={"Authorization": f"Bearer {api_key}", "Content-Type": "application/json"}
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))["choices"][0]["message"]["content"].strip()

def _call_gemini(api_key: str, messages: list) -> str:
    url = (
        "https://generativelanguage.googleapis.com/v1beta/models/"
        f"gemini-2.0-flash:generateContent?key={api_key}"
    )
    prompt_text = "\n".join([f"{m['role'].upper()}: {m['content']}" for m in messages])
    req = urllib.request.Request(
        url,
        data=json.dumps({
            "contents": [{"parts": [{"text": prompt_text}]}],
            "generationConfig": {"responseMimeType": "application/json", "temperature": 0.1}
        }).encode("utf-8"),
        headers={"Content-Type": "application/json"}
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))["candidates"][0]["content"]["parts"][0]["text"].strip()

def _offline_fallback(user_text: str) -> dict:
    """Instant offline fallback if Ollama and all cloud API keys are unavailable."""
    t = user_text.lower().strip()
    if "time" in t:
        return {"type": "speech", "reply": f"The current time is {datetime.now().strftime('%I:%M %p')}, Mr. Mayank."}
    if "date" in t or "today" in t:
        return {"type": "speech", "reply": f"Today is {datetime.now().strftime('%A, %B %d, %Y')}."}
    if t.startswith("open "):
        app = t.replace("open ", "", 1).strip()
        return {"type": "action", "tool": "open_app", "args": {"app_name": app}}
    if "youtube" in t or t.startswith("play "):
        topic = t.replace("play", "").replace("on youtube", "").replace("youtube", "").strip()
        return {"type": "action", "tool": "play_youtube", "args": {"topic": topic or "music"}}
    if t.startswith("call "):
        contact = t.replace("call ", "", 1).strip()
        return {"type": "action", "tool": "make_call", "args": {"contact_name": contact}}
    return {"type": "speech", "reply": "My cloud brains are offline right now, Mr. Mayank, but I can still open apps, play YouTube, make calls, or tell the time."}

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

    # 2. Groq Keys + High-Limit Model Fallback
    if not raw_content:
        for model in GROQ_MODELS:
            for key in GROQ_KEYS:
                if key.startswith("YOUR_"): continue
                try:
                    raw_content = _call_groq(key, model, chat_history)
                    break
                except Exception:
                    continue
            if raw_content:
                break

    # 3. Gemini Keys Fallback
    if not raw_content:
        for key in GEMINI_KEYS:
            if key.startswith("YOUR_"): continue
            try:
                raw_content = _call_gemini(key, chat_history)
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
