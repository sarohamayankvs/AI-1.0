import csv
import os
import re
import subprocess
import time
import pyautogui
import pyperclip
import pywhatkit

CSV_PATH = os.path.join("brain", "contacts.csv")

FAST_APPS = {
    "notepad": "notepad.exe",
    "calculator": "calc.exe",
    "paint": "mspaint.exe",
    "chrome": "chrome.exe",
    "google chrome": "chrome.exe",
    "edge": "msedge.exe",
    "explorer": "explorer.exe",
    "file explorer": "explorer.exe",
    "cmd": "cmd.exe",
}

def find_contact_number(name: str):
    if not os.path.exists(CSV_PATH):
        return None
    name = name.lower().strip()
    with open(CSV_PATH, mode="r", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            full_name = f"{row.get('First Name', '')} {row.get('Last Name', '')}".lower()
            if name in full_name:
                raw = row.get("Phone 1 - Value", "").split(":::")[0].strip()
                digits = re.sub(r"[^\d+]", "", raw)
                if len(digits) == 10 and not digits.startswith("+"):
                    digits = "+91" + digits
                return digits
    return None

def launch_pc_app(app_name: str):
    key = app_name.lower().strip()
    if key in FAST_APPS:
        subprocess.Popen(f"start {FAST_APPS[key]}", shell=True)
        return
    # Instant fallback for other installed apps
    pyautogui.press("win")
    time.sleep(0.4)
    pyperclip.copy(app_name)
    pyautogui.hotkey("ctrl", "v")
    time.sleep(0.5)
    pyautogui.press("enter")

def execute_pc_action(tool: str, args: dict) -> str:
    if tool == "open_app":
        app_name = args.get("app_name", "")
        launch_pc_app(app_name)
        return f"Opening {app_name}, Mr. Mayank."

    elif tool == "do_in_app":
        app_name = args.get("app_name", "")
        action = args.get("action_type", "")
        text = args.get("target_text", "")

        launch_pc_app(app_name)
        if action == "open" or not text:
            return f"Opening {app_name}, Mr. Mayank."

        time.sleep(1.2)  # Fast 1.2s wait for window focus

        if action in ["search", "play_media"]:
            pyautogui.hotkey("ctrl", "k")
            time.sleep(0.2)
            pyperclip.copy(text)
            pyautogui.hotkey("ctrl", "v")
            time.sleep(0.3)
            pyautogui.press("enter")
            if action == "play_media":
                time.sleep(0.8)
                pyautogui.press("enter")
            return f"Done. Searching {text} in {app_name}."

        elif action == "type_text":
            pyperclip.copy(text)
            pyautogui.hotkey("ctrl", "v")
            return f"Typed that into {app_name}."

        elif action == "press_shortcut":
            keys = [k.strip().lower() for k in text.split("+")]
            pyautogui.hotkey(*keys)
            return f"Pressed {text} in {app_name}."

    elif tool == "play_youtube":
        topic = args.get("topic", "")
        pywhatkit.playonyt(topic)
        return f"Playing {topic} on YouTube."

    elif tool == "send_whatsapp":
        contact = args.get("contact_name", "")
        message = args.get("message", "")
        number = find_contact_number(contact)
        if not number:
            return f"I couldn't find {contact} in your contacts file."
        pywhatkit.sendwhatmsg_instantly(number, message, wait_time=12, tab_close=True)
        return f"Sent WhatsApp message to {contact}."

    elif tool == "make_call":
        contact = args.get("contact_name", "")
        number = find_contact_number(contact)
        if not number:
            return f"I couldn't find {contact} in your contacts file."
        os.system(f"start tel:{number}")
        return f"Calling {contact} now."

    return "Action complete."

    