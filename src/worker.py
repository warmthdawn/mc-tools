"""Private entrypoint. Launch material travels only through a parent-owned pipe."""
import json
import sys
from env.supervisor import worker

if __name__ == "__main__":
    worker(json.load(sys.stdin))
