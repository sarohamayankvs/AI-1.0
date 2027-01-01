import os
import threading
import time
from colorama import Fore, Style, init
import speech_recognition as sr

init(autoreset=True)

stop_printing = False
recognized_output = ""


def print_loop():
  while not stop_printing:
    print(
        "\r" + Fore.LIGHTGREEN_EX + "I AM LISTENING...", end="", flush=True
    )
    print(Style.RESET_ALL, end="", flush=True)
    time.sleep(0.5)


def listen():
  global stop_printing, recognized_output
  recognizer = sr.Recognizer()
  recognizer.dynamic_energy_threshold = (
      False  # Locked so it doesn't cut off softer end words
  )
  recognizer.energy_threshold = 250  # Sensitive enough for full sentences
  recognizer.pause_threshold = 2.5  # Waits 2.5s of silence before finishing
  recognizer.non_speaking_duration = 0.5

  with sr.Microphone() as source:
    recognizer.adjust_for_ambient_noise(source, duration=0.5)
    while True:
      try:
        audio = recognizer.listen(source, timeout=None)
        print("\r" + Fore.LIGHTYELLOW_EX + " Got It ", end="", flush=True)
        recognized_txt = recognizer.recognize_google(
            audio, language="en-IN"
        ).lower()
        if recognized_txt:
          print(
              "\r" + Fore.BLUE + "Mr. Mayank: " + recognized_txt + "          "
          )
          recognized_output = recognized_txt
          stop_printing = True
          return recognized_txt
      except sr.UnknownValueError:
        pass
      except Exception as e:
        print(f"\n[EAR ERROR]: {e}")
        stop_printing = True
        return ""
      finally:
        print("\r", end="", flush=True)


def get_voice_input():
  global stop_printing, recognized_output
  stop_printing = False
  recognized_output = ""

  listen_thread = threading.Thread(target=listen)
  print_thread = threading.Thread(target=print_loop)
  listen_thread.start()
  print_thread.start()
  listen_thread.join()
  print_thread.join()

  return recognized_output


if __name__ == "__main__":
  os.system("cls" if os.name == "nt" else "clear")
  while True:
    text = get_voice_input()
    if text and ("shut off" in text or "shut up" in text):
      print(Fore.RED + "Shutting down...")
      break
