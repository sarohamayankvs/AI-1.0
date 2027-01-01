from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel
from brain.llm import think
from hands.pc_actions import execute_pc_action

app = FastAPI()

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

class RequestData(BaseModel):
    text: str
    execute_on: str = "mobile"  # "mobile" sends JSON back to phone app; "pc" runs on Windows

@app.post("/ask")
def ask(req: RequestData):
    decision = think(req.text)
    if decision["type"] == "action" and req.execute_on == "pc":
        reply = execute_pc_action(decision["tool"], decision["args"])
        return {"type": "speech", "reply": reply}
    return decision
