---
name: workspace-terminal
description: >-
  Fast operational guide for RikkaHub's built-in Linux workspace terminal (PRoot/SSH) and API Key Vault.
  Use before running shell commands, installing packages, managing background processes, or using/generating
  API keys in the terminal so you never waste turns probing environment limits.
---

# RikkaHub Workspace Terminal & API Key Vault

Follow these rules whenever you use `workspace_shell`, `workspace_read_file`, `workspace_write_file`, or `workspace_edit_file`.

## 1. Environment & Real Limits (Do Not Probe Repeatedly)

- **Sandbox model:** Local workspaces run inside an unprivileged **PRoot Linux rootfs** on Android (remote workspaces run over SSH).
- **No systemd, no Docker, no kernel modules:** Do not run `systemctl`, `service`, `docker`, or `sudo` (PRoot fakes UID 0; run commands directly).
- **No background `&` processes:** Processes backgrounded with `&` are killed as soon as `workspace_shell` returns. Always pass `run_in_background: true` for servers, watchers, or long builds, then wait for the completion notice or inspect with `workspace_shell_output` / stop with `workspace_shell_kill`.
- **Timeouts:** Default command timeout is **30s**, maximum is **600s** (`timeout: 600`). Set `timeout` upfront for installs, builds, or downloads instead of letting them fail at 30s.
- **Large output truncation:** Tool outputs larger than **32 KB** are automatically saved to `/tool_outputs/<id>.txt`. Read slices with `head`, `tail`, or `grep` instead of dumping huge files to stdout.
- **File read limit:** `workspace_read_file` supports UTF-8 text and images up to **8 MB**. For larger files, inspect with `head`/`tail`/`grep` in `workspace_shell`.
- **Android shared storage mounts:** Symlinks and hard links (`ln`) fail on Android shared storage. Always run `npm`, `pnpm`, `pip`, `git`, or compilers inside `/workspace` and copy final outputs back if needed.

## 2. Mount Layout

- `/workspace` — Persistent writable workspace root (default `cwd`).
- `/upload` — Read-only user-uploaded files. Copy to `/workspace` before editing.
- `/tool_outputs` — Saved full text of truncated tool outputs.
- `/skills` — Writable user skills (`/skills/<name>/SKILL.md`).
- `/builtin_skills` — Read-only built-in skills.

## 3. Fast One-Shot Check (Never Waste Multiple Turns)

If you need to know what tools are installed, run **one** combined command rather than separate calls:

```sh
uname -m; for b in python3 node npm bun git curl wget jq; do command -v "$b" >/dev/null && printf "%s " "$b"; done; echo
```

Use `workspace_edit_file` for targeted edits instead of rewriting large files with `cat << EOF`.

## 4. API Key Vault (Zero-Leak Key Usage & Auto-Save)

- **Check saved keys first:** Call `list_secrets` to see which API keys are already saved on the device. You only see key names, `$ALIAS` env vars, and `{{secret:ALIAS}}` placeholders—never raw values.
- **Request missing keys safely:** Never ask the user to paste an API key or token in chat. Call `request_secret(alias="KEY_NAME", reason="...")` so the app shows a private masked input card.
- **Auto-injected into terminal:** Every saved Vault key is **automatically injected as an environment variable (`$ALIAS`)** in memory for every `workspace_shell` command (nothing is written to disk). Just reference `$GITHUB_TOKEN`, `$OPENAI_API_KEY`, etc. directly in `curl`, Python (`os.environ["ALIAS"]`), or Node (`process.env.ALIAS`).
- **Auto-save newly generated keys without seeing them:** When running a **foreground** command (`run_in_background: false`) that generates/refreshes an API key or auth token:
  - Pass `save_secret_alias: "MY_API_KEY"` (and optional `save_secret_json_key: "access_token"` or dot-path like `"data.api_key"` if the command outputs JSON), **OR**
  - Print a line in stdout formatted as `RIKKAHUB_SECRET_SET:MY_API_KEY=<value>`.
  - The app automatically encrypts and saves the new key to the device Vault, masks only the key value as `[SAVED_TO_VAULT:MY_API_KEY]`, and still returns the rest of the command result to you.
- **Never try to print or dump secrets:** All saved secret values are automatically scrubbed to `[REDACTED:ALIAS]` before output reaches you.
