import asyncio
import os
import threading
import edge_tts
import pygame

VOICE = "en-AU-WilliamNeural"
BUFFER_SIZE = 1024


def remove_file(file_path):
  max_attempts = 3
  attempts = 0
  while attempts < max_attempts:
    try:
      if os.path.exists(file_path):
        os.remove(file_path)
      break
    except Exception as e:
      print(f"error : {e}")
      attempts += 1


async def amian(TEXT, output_file) -> None:
  try:
    cm_txt = edge_tts.Communicate(TEXT, VOICE)
    await cm_txt.save(output_file)
    thread = threading.Thread(target=play_audio, args=(output_file,))
    thread.start()
    thread.join()
  except Exception as e:
    print(f"error : {e}")
  finally:
    remove_file(output_file)


def play_audio(file_path):
  try:
    pygame.init()
    pygame.mixer.init()
    sound = pygame.mixer.Sound(file_path)
    sound.play()
    while pygame.mixer.get_busy():
      pygame.time.Clock().tick(10)
    pygame.mixer.quit()
    pygame.quit()
  except Exception as e:
    print(f"error : {e}")


def speak(TEXT, output_file=None):
  if output_file is None:
    output_file = os.path.join(os.getcwd(), "speak.mp3")
  asyncio.run(amian(TEXT, output_file))


# Only runs if you run speak.py directly
if __name__ == "__main__":
  speak("WELCOME TO THE WORLD OF AI")
