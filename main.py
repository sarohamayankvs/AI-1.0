import os
from brain.llm import think, warmup  
from hands.pc_actions import execute_pc_action
from head.ear import get_voice_input
from head.speak import speak


def run_jarvis():
  os.system("cls" if os.name == "nt" else "clear")
  warmup() 
  speak("Systems online, Mr. Mayank. How can I help?")

  while True:
    query = get_voice_input()
    if not query:
      continue


    if any(word in query.lower() for word in ["shut off", "shut up", "goodbye"]):
      speak("Shutting down. Goodbye, Mr. Mayank.")
      break

    print("1. Calling brain...")
    decision = think(query)
    print("2. Brain returned:", decision)

    if decision.get("type") == "action":
      reply = execute_pc_action(
          decision.get("tool", ""), decision.get("args", {})
      )
      speak(reply)
    else:
      speak(decision.get("reply", "I heard you."))


if __name__ == "__main__":
  run_jarvis()
