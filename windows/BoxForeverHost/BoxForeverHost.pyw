"""BoxForever Host for Windows."""

import ctypes
import json
import os
from pathlib import Path
from queue import Empty, SimpleQueue
import subprocess
import sys
import tempfile
from threading import Thread
import tkinter as tk
from tkinter import filedialog, messagebox, ttk
import webbrowser

from library import catalog
from server import HostServer
import tailscale


SETTINGS = Path(os.environ["LOCALAPPDATA"]) / "BoxForever Host" / "settings.json"


def read_settings():
    try:
        config = json.loads(SETTINGS.read_text(encoding="utf-8"))
        return config["folder"], config.get("enabled", True)
    except (OSError, ValueError, KeyError, TypeError):
        return "", False


def save_settings(folder, enabled):
    SETTINGS.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=SETTINGS.parent, delete=False) as file:
        json.dump({"folder": folder, "enabled": enabled}, file)
    try:
        os.replace(file.name, SETTINGS)
    finally:
        Path(file.name).unlink(missing_ok=True)


class Window:
    def __init__(self):
        self.ui = tk.Tk()
        self.ui.title("BoxForever Host")
        icon = Path(__file__).with_name("boxforever.png")
        if icon.is_file():
            self.ui.iconphoto(True, tk.PhotoImage(file=icon))
        self.ui.minsize(630, 405)
        self.ui.protocol("WM_DELETE_WINDOW", self.close)
        self.events = SimpleQueue()
        self.folder, self.enabled = read_settings()
        self.snapshot = None
        self.server = None
        self.connection = None
        self.login = None
        self.pending = set()
        self.executable = None
        self.signed_in = None
        self.needs_elevation = False
        self.last_setup_error = False
        self.waiting_https = False
        self.closing = False
        self.closed = False
        self.generation = 0
        self.serve_generation = 0
        self.route_ready = False
        self.opened_links = set()

        style = ttk.Style(self.ui)
        style.configure("Title.TLabel", font=("Segoe UI", 23, "bold"))
        style.configure("Section.TLabel", font=("Segoe UI", 10, "bold"))
        style.configure("TButton", padding=(10, 5))
        frame = ttk.Frame(self.ui, padding=(22, 18))
        frame.pack(fill="both", expand=True)
        frame.columnconfigure(0, weight=1)
        ttk.Label(frame, text="BoxForever Host", style="Title.TLabel").grid(row=0, column=0, sticky="w")
        ttk.Label(frame, text="Сетевая библиотека игр первой Xbox").grid(row=1, column=0, sticky="w", pady=(1, 16))

        ttk.Label(frame, text="Папка на ПК", style="Section.TLabel").grid(row=2, column=0, sticky="w")
        self.folder_text = tk.StringVar(value=self.folder)
        ttk.Entry(frame, textvariable=self.folder_text, state="readonly").grid(row=3, column=0, sticky="ew", pady=(4, 6))
        self.browse = ttk.Button(frame, text="Выбрать папку…", command=self.choose)
        self.browse.grid(row=3, column=1, padx=(10, 0), pady=(4, 6), sticky="ew")
        self.library_text = tk.StringVar(value="Выберите папку с образами XISO.")
        ttk.Label(frame, textvariable=self.library_text, wraplength=560).grid(row=4, column=0, columnspan=2, sticky="w")
        ttk.Separator(frame).grid(row=5, column=0, columnspan=2, sticky="ew", pady=15)

        ttk.Label(frame, text="Подключение Android", style="Section.TLabel").grid(row=6, column=0, sticky="w")
        self.address = tk.StringVar()
        ttk.Entry(frame, textvariable=self.address, state="readonly").grid(row=7, column=0, sticky="ew", pady=(4, 6))
        self.copy = ttk.Button(frame, text="Копировать адрес", command=self.copy_address, state="disabled")
        self.copy.grid(row=7, column=1, padx=(10, 0), pady=(4, 6), sticky="ew")
        ttk.Label(frame, text="В BoxForever откройте «Добавить сетевую папку» → «BoxForever Host».\n"
                            "На ПК и Android войдите в Tailscale под одной учётной записью.",
                  wraplength=570).grid(row=8, column=0, columnspan=2, sticky="w")

        self.status = tk.StringVar(value="Проверяем Tailscale…")
        ttk.Label(frame, textvariable=self.status, wraplength=570).grid(row=9, column=0, columnspan=2, sticky="w", pady=(12, 8))
        actions = ttk.Frame(frame)
        actions.grid(row=10, column=0, columnspan=2, sticky="w")
        self.setup = ttk.Button(actions, text="Tailscale", command=self.setup_click, state="disabled")
        self.setup.pack(side="left", padx=(0, 8))
        self.share = ttk.Button(actions, command=self.toggle_share)
        self.share.pack(side="left")
        self.render_buttons()

        self.ui.after(100, self.drain)
        self.ui.after(0, self.check_tailscale)
        self.ui.after(0, self.poll_catalog)

    def job(self, name, function, *args):
        if name in self.pending:
            return
        self.pending.add(name)

        def run():
            try:
                self.events.put((name, function(*args), None))
            except (OSError, ValueError, subprocess.SubprocessError) as error:
                self.events.put((name, None, error))

        Thread(target=run, daemon=True).start()

    def choose(self):
        folder = filedialog.askdirectory(parent=self.ui, initialdir=self.folder or None, mustexist=True,
                                       title="Папка с играми первой Xbox")
        if not folder:
            return
        if self.server:
            self.server.library = None
        self.generation += 1
        self.folder = folder
        self.folder_text.set(folder)
        self.snapshot = None
        self.library_text.set("Читаем каталог XISO…")
        self.enabled = True
        self.persist()
        self.last_setup_error = False
        self.scan()
        self.render_buttons()

    def scan(self):
        if self.folder:
            prior = self.snapshot[1] if self.snapshot else {}
            self.job("catalog", lambda folder, generation: (generation, catalog(folder, prior)),
                     self.folder, self.generation)

    def poll_catalog(self):
        self.scan()
        self.ui.after(15000, self.poll_catalog)

    def check_tailscale(self):
        def check():
            exe = tailscale.executable()
            if exe is None:
                return None, None, False
            status = tailscale.read_json(exe, "status", "--json")
            return exe, tailscale.signed_in(status), bool(status.get("CertDomains"))

        self.job("status", check)
        self.ui.after(4000, self.check_tailscale)

    def setup_click(self):
        if self.needs_elevation:
            self.relaunch_admin()
            return
        if self.executable is None:
            webbrowser.open(tailscale.DOWNLOAD_URL)
            return
        if self.signed_in is not None:
            self.last_setup_error = False
            self.start()
            return
        if self.login and self.login.poll() is None:
            return
        try:
            self.login = tailscale.begin(self.executable, "up")
            self.watch(self.login, "login")
            self.status.set("Войдите в Tailscale в браузере.")
        except OSError as error:
            self.status.set(str(error))

    def relaunch_admin(self):
        args = [] if getattr(sys, "frozen", False) else [str(Path(__file__).resolve())]
        shell_execute = ctypes.windll.shell32.ShellExecuteW
        shell_execute.restype = ctypes.c_void_p
        os.environ["PYINSTALLER_RESET_ENVIRONMENT"] = "1"
        try:
            result = shell_execute(None, "runas", sys.executable, subprocess.list2cmdline(args), None, 1)
        finally:
            os.environ.pop("PYINSTALLER_RESET_ENVIRONMENT", None)
        if result is not None and result > 32:
            self.close()
        else:
            self.status.set("Windows не разрешила настроить Tailscale Serve.")

    def start(self):
        if (self.closing or not self.enabled or self.snapshot is None or self.signed_in is None or self.connection is not None or
                self.last_setup_error or self.waiting_https or "serve" in self.pending):
            return
        if self.server is None:
            try:
                self.server = HostServer()
                Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.1}, daemon=True).start()
            except OSError:
                self.last_setup_error = True
                self.status.set("Не удалось запустить BoxForever Host. Возможно, он уже открыт в другом окне.")
                return
        self.server.library = (self.signed_in[0], *self.snapshot)
        self.status.set("Подключаем частный адрес Tailscale…")
        self.job("serve", lambda exe, generation: (generation, tailscale.serve(exe)), self.executable, self.serve_generation)

    def watch(self, process, name):
        def read():
            with process.stdout as stream:
                for line in stream:
                    self.events.put((name + "-line", (process, line.strip()), None))
            self.events.put((name + "-exit", (process, process.wait()), None))

        Thread(target=read, daemon=True).start()

    def drain(self):
        try:
            while True:
                name, value, error = self.events.get_nowait()
                self.pending.discard(name)
                self.apply_event(name, value, error)
                if self.closing and "serve" not in self.pending:
                    self.close()
                    return
        except Empty:
            pass
        if not self.closed:
            self.render_buttons()
            self.ui.after(120, self.drain)

    def apply_event(self, name, value, error):
        if name == "catalog":
            if error:
                self.library_text.set(f"Папка недоступна. {error}")
                self.snapshot = None
                if self.server:
                    self.server.library = None
            elif value[0] == self.generation:
                self.snapshot = value[1]
                if (self.server and self.enabled and self.signed_in and
                        (self.connection is not None or "serve" in self.pending)):
                    self.server.library = (self.signed_in[0], *self.snapshot)
                count = len(self.snapshot[1])
                self.library_text.set(f"Образов первой Xbox: {count}" if count else "В папке пока нет образов первой Xbox в формате XISO.")
                self.start()
            else:
                self.scan()
                return
        elif name == "status":
            if error:
                self.stop()
                self.executable = tailscale.executable()
                self.signed_in = None
                self.status.set(str(error))
                return
            self.executable, identity, https_enabled = value
            if identity != self.signed_in:
                self.stop()
                self.last_setup_error = False
                self.waiting_https = False
                self.signed_in = identity
            if self.waiting_https and https_enabled and self.connection is None:
                self.waiting_https = False
            if self.executable is None:
                self.status.set("Для доступа через интернет установите Tailscale.")
            elif identity is None:
                self.status.set("Войдите в Tailscale." if not self.login else "Завершите вход в Tailscale в браузере.")
            elif not self.enabled:
                self.status.set("Доступ к библиотеке закрыт." if self.folder else "Tailscale подключён. Выберите папку на ПК.")
            else:
                self.start()
        elif name == "serve":
            if error:
                self.setup_error(str(error))
            else:
                generation, process = value
                if self.closing or not self.enabled or generation != self.serve_generation:
                    if process.poll() is None:
                        process.terminate()
                    process.stdout.close()
                else:
                    self.connection = process
                    self.watch(process, "serve")
        elif name in {"serve-line", "login-line"}:
            process, line = value
            if process not in (self.connection, self.login):
                return
            if name == "serve-line" and self.signed_in and line.lower().rstrip("/") == self.signed_in[1]:
                self.waiting_https = False
                self.address.set(self.signed_in[1])
                self.status.set("Папка доступна через Tailscale.")
                self.route_ready = True
            elif link := tailscale.login_link(line):
                if name == "serve-line":
                    self.waiting_https = True
                    self.status.set("Подтвердите включение Serve в браузере.")
                if link not in self.opened_links:
                    self.opened_links.add(link)
                    webbrowser.open(link)
            elif line and any(word in line.casefold() for word in ("error", "denied", "failed", "administrator")):
                self.status.set(line)
        elif name == "serve-exit" and value[0] is self.connection:
            if self.waiting_https and not self.route_ready:
                self.stop()
            else:
                self.setup_error(self.status.get() if not self.route_ready else "Соединение с Tailscale закрыто.")
        elif name == "login-exit" and value[0] is self.login:
            self.login = None

    def setup_error(self, message):
        self.stop()
        self.last_setup_error = True
        self.needs_elevation = not ctypes.windll.shell32.IsUserAnAdmin() and any(
            word in message.casefold() for word in ("denied", "administrator", "доступ запрещён", "permission", "401", "403")
        )
        self.status.set(message or "Не удалось открыть доступ в Tailscale.")

    def toggle_share(self):
        self.enabled = not self.enabled
        self.persist()
        if not self.enabled:
            self.stop()
            self.status.set("Доступ к библиотеке закрыт.")
        else:
            self.last_setup_error = False
            self.start()
            self.scan()
        self.render_buttons()

    def render_buttons(self):
        self.share.configure(text="Закрыть доступ" if self.enabled else "Открыть доступ",
                             state="normal" if self.folder else "disabled")
        self.copy.configure(state="normal" if self.route_ready else "disabled")
        if self.needs_elevation:
            self.setup.configure(text="Разрешить доступ", state="normal")
        elif self.executable is None:
            self.setup.configure(text="Установить Tailscale", state="normal")
        elif self.signed_in is None:
            self.setup.configure(text="Войти в Tailscale", state="disabled" if self.login else "normal")
        else:
            self.setup.configure(text="Повторить подключение", state="normal" if self.last_setup_error else "disabled")

    def copy_address(self):
        self.ui.clipboard_clear()
        self.ui.clipboard_append(self.address.get())
        self.status.set("Адрес скопирован.")

    def persist(self):
        try:
            save_settings(self.folder, self.enabled)
        except OSError as error:
            messagebox.showwarning("BoxForever Host", f"Не удалось запомнить папку.\n{error}", parent=self.ui)

    def stop(self):
        self.serve_generation += 1
        if self.server:
            self.server.library = None
        if self.connection:
            if self.connection.poll() is None:
                self.connection.terminate()
            self.connection = None
        self.address.set("")
        self.route_ready = False
        self.needs_elevation = False

    def close(self):
        self.closing = True
        self.stop()
        if self.login and self.login.poll() is None:
            self.login.terminate()
        if "serve" in self.pending:
            self.ui.withdraw()
            return
        if self.server:
            self.server.shutdown()
            self.server.server_close()
        self.closed = True
        self.ui.destroy()


if __name__ == "__main__":
    Window().ui.mainloop()
