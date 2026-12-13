"""Interactive Chat Completions client for the standalone project terminal."""

import http.client
import json
import os
from pathlib import Path
from urllib.parse import urlsplit
import sys


MAX_FILE_BYTES = 32 * 1024
MAX_RESPONSE_BYTES = 512 * 1024
MAX_HISTORY_MESSAGES = 12


def validate_config(config):
    if not isinstance(config, dict):
        raise ValueError("Configure the base URL, model, and API key in Narutama.")
    base_url = config.get("baseUrl")
    model = config.get("model")
    key = config.get("apiKey")
    if not isinstance(base_url, str) or not 0 < len(base_url) <= 2048 or not base_url.isascii():
        raise ValueError("Enter a valid API base URL.")
    try:
        url = urlsplit(base_url)
        valid_port = url.port is None or url.port > 0
    except ValueError:
        raise ValueError("Enter a valid API base URL.") from None
    loopback = url.hostname in ("localhost", "127.0.0.1", "::1")
    if (not url.hostname or url.username is not None or url.query or url.fragment or not valid_port or
            any(ord(char) <= 32 or ord(char) == 127 for char in base_url) or
            not (url.scheme == "https" or (url.scheme == "http" and loopback))):
        raise ValueError("Use an HTTPS base URL or an HTTP loopback address.")
    if not isinstance(model, str) or not model.strip() or len(model) > 256 or not model.isprintable():
        raise ValueError("Enter the provider's model ID.")
    if not isinstance(key, str) or len(key) > 4096 or any(not 33 <= ord(char) <= 126 for char in key):
        raise ValueError("Enter a valid API key.")
    return url


def complete(config, endpoint, messages):
    path = endpoint.path.rstrip("/") or "/v1"
    if not path.endswith("/chat/completions"):
        path += "/chat/completions"
    connection_type = http.client.HTTPSConnection if endpoint.scheme == "https" else http.client.HTTPConnection
    connection = connection_type(endpoint.hostname, endpoint.port, timeout=60)
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if config["apiKey"]:
        headers["Authorization"] = "Bearer " + config["apiKey"]
    try:
        connection.request("POST", path, json.dumps({"model": config["model"], "messages": messages}), headers)
        response = connection.getresponse()
        if response.status != 200:
            hints = {
                401: "Check the API key.",
                403: "Check access to this model.",
                404: "Check the base URL and model ID.",
                429: "Check the provider's rate limit and quota.",
            }
            raise ValueError(f"Provider returned HTTP {response.status}. {hints.get(response.status, '')}".strip())
        data = response.read(MAX_RESPONSE_BYTES + 1)
    except (OSError, http.client.HTTPException):
        raise ValueError("Couldn't reach the provider. Check its address and network connection.") from None
    finally:
        connection.close()
    if len(data) > MAX_RESPONSE_BYTES:
        raise ValueError("Provider response exceeded the supported size.")
    try:
        text = json.loads(data)["choices"][0]["message"]["content"]
    except (ValueError, KeyError, TypeError, IndexError):
        raise ValueError("Provider did not return a Chat Completions message.") from None
    if not isinstance(text, str) or not text.strip():
        raise ValueError("Provider returned an empty text response.")
    return text


def read_project_file(root, relative_path):
    relative = Path(relative_path)
    if relative.is_absolute():
        raise ValueError("Use a path relative to the project.")
    try:
        path = (root / relative).resolve(strict=True)
        if not path.is_relative_to(root) or not path.is_file():
            raise ValueError("Choose a file inside this project.")
        with path.open("rb") as file:
            content = file.read(MAX_FILE_BYTES + 1)
        if len(content) > MAX_FILE_BYTES:
            raise ValueError("The file exceeds the 32 KiB context limit.")
        return path.relative_to(root).as_posix(), content.decode("utf-8")
    except (OSError, RuntimeError, UnicodeError):
        raise ValueError("Couldn't read this file as UTF-8 text.") from None


def terminal_text(text):
    return "".join(char for char in text if char.isprintable() or char in "\n\t")


def run(config):
    endpoint = validate_config(config)
    root = Path.cwd().resolve()
    history = []
    files = {}
    print(f"OpenAI-compatible Agent · {terminal_text(config['model'])}")
    print("Enter a prompt, or type /help for project context commands.")
    while True:
        try:
            prompt = input("api-agent > ").strip()
            if prompt == "/exit":
                return
            if prompt == "/help":
                print("/add <project file>  Include a UTF-8 file in your next message\n"
                      "/clear  Clear queued files and conversation history\n"
                      "/exit   Close this terminal")
            elif prompt == "/clear":
                files.clear()
                history.clear()
                print("Context cleared.")
            elif prompt.startswith("/add "):
                path, content = read_project_file(root, prompt.removeprefix("/add ").strip())
                if path not in files and len(files) >= 4:
                    raise ValueError("Add up to four files per message.")
                files[path] = content
                print(f"Added {terminal_text(path)} to the next message.")
            elif prompt:
                if len(prompt) > 16 * 1024:
                    raise ValueError("Prompt exceeds the 16 KiB limit.")
                context = "\n\n".join(f"Project file: {path}\n{content}" for path, content in files.items())
                message = {"role": "user", "content": f"{prompt}\n\n{context}" if context else prompt}
                answer = complete(config, endpoint, [*history, message])
                if config["apiKey"]:
                    answer = answer.replace(config["apiKey"], "[redacted]")
                print(terminal_text(answer))
                history = [*history, message, {"role": "assistant", "content": answer}][-MAX_HISTORY_MESSAGES:]
                files.clear()
        except ValueError as error:
            print(error)
        except (EOFError, KeyboardInterrupt):
            print()
            return


if __name__ == "__main__":
    with os.fdopen(int(sys.argv[1]), "r", encoding="utf-8") as pipe:
        settings = json.load(pipe)
    run(settings)
