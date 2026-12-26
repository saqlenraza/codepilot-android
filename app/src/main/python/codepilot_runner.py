"""
CodePilot Embedded CPython Runner (Chaquopy).
Executes real Python scripts, -c snippets, -m modules (including http.server, unittest,
json.tool, py_compile), and manages project-scoped pure-Python site-packages with live
stdout/stderr streaming, working directory isolation, environment variables, cooperative
cancellation + execution timeout via sys.settrace, and real exit codes.
"""

import io
import os
import platform
import runpy
import sys
import threading
import time
import traceback


class _LiveStream(io.TextIOBase):
    def __init__(self, emit_fn, is_error=False):
        self._emit = emit_fn
        self._is_error = is_error
        self._buf = ""

    def write(self, s):
        if not s:
            return 0
        if isinstance(s, bytes):
            s = s.decode("utf-8", errors="replace")
        self._buf += s
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            self._emit(line.rstrip("\r"), self._is_error)
        return len(s)

    def flush(self):
        if self._buf:
            self._emit(self._buf.rstrip("\r"), self._is_error)
            self._buf = ""

    def isatty(self):
        return False


class _ExecutionCancelled(BaseException):
    """Raised cooperatively via sys.settrace when cancellation is requested."""


class _ExecutionTimeout(BaseException):
    """Raised cooperatively via sys.settrace when timeout_seconds expires."""


_exec_lock = threading.Lock()
_cancel_event = threading.Event()
DEFAULT_TIMEOUT_SECONDS = 30.0


def request_cancel():
    """Thread-safe signal requesting the active Python execution to stop cleanly."""
    _cancel_event.set()


def reset_cancel():
    """Clears any pending cancellation signal prior to starting a new execution."""
    _cancel_event.clear()


def is_cancel_requested():
    """Returns True if cooperative cancellation has been requested."""
    return _cancel_event.is_set()


def _make_trace_fn(deadline_monotonic):
    def _trace(frame, event, arg):
        if _cancel_event.is_set():
            raise _ExecutionCancelled("Python execution cancelled by user.")
        if deadline_monotonic is not None and time.monotonic() >= deadline_monotonic:
            raise _ExecutionTimeout("Python execution timed out.")
        return _trace
    return _trace


def get_version_string():
    return f"Python {platform.python_version()}"


def get_runtime_info():
    return {
        "version": platform.python_version(),
        "implementation": platform.python_implementation(),
        "executable": sys.executable or "embedded-cpython",
        "prefix": sys.prefix,
        "platform": sys.platform,
    }


def _apply_env(env_map):
    previous = {}
    if not env_map:
        return previous
    for k, v in env_map.items():
        ks = str(k)
        previous[ks] = os.environ.get(ks)
        os.environ[ks] = str(v)
    return previous


def _restore_env(previous):
    for k, old_val in previous.items():
        if old_val is None:
            os.environ.pop(k, None)
        else:
            os.environ[k] = old_val


def execute_python(
    mode,
    target,
    args_list,
    working_dir,
    site_packages_dirs,
    env_map,
    emit_fn,
    timeout_seconds=DEFAULT_TIMEOUT_SECONDS,
):
    """
    Runs real CPython code in-process on a dedicated worker thread.
    mode: "version" | "code" | "file" | "module"
    timeout_seconds: maximum wall-clock seconds before _ExecutionTimeout (<= 0 disables timeout).
    Returns integer exit code (130 if cancelled, 124 if timed out).
    """
    if mode == "version":
        emit_fn(f"Python {platform.python_version()}", False)
        return 0

    with _exec_lock:
        reset_cancel()
        old_cwd = os.getcwd()
        old_argv = list(sys.argv)
        old_path = list(sys.path)
        old_stdout = sys.stdout
        old_stderr = sys.stderr
        old_trace = sys.gettrace()
        old_env = _apply_env(env_map)

        out_stream = _LiveStream(emit_fn, is_error=False)
        err_stream = _LiveStream(emit_fn, is_error=True)

        deadline = None
        if timeout_seconds is not None:
            try:
                t_val = float(timeout_seconds)
                if t_val > 0:
                    deadline = time.monotonic() + t_val
            except (TypeError, ValueError):
                deadline = time.monotonic() + DEFAULT_TIMEOUT_SECONDS

        trace_fn = _make_trace_fn(deadline)
        exit_code = 0
        try:
            if working_dir and os.path.isdir(working_dir):
                os.chdir(working_dir)

            # Prepend project working dir + installed pure-Python site-packages
            extra_paths = []
            if working_dir and os.path.isdir(working_dir):
                extra_paths.append(working_dir)
            if site_packages_dirs:
                for p in site_packages_dirs:
                    ps = str(p)
                    if ps and os.path.isdir(ps) and ps not in extra_paths:
                        extra_paths.append(ps)
            for p in reversed(extra_paths):
                if p in sys.path:
                    sys.path.remove(p)
                sys.path.insert(0, p)

            sys.stdout = out_stream
            sys.stderr = err_stream
            sys.settrace(trace_fn)

            py_args = [str(a) for a in (args_list or [])]

            if mode == "code":
                sys.argv = ["-c"] + py_args
                globs = {"__name__": "__main__", "__file__": "<string>"}
                code_obj = compile(str(target), "<string>", "exec")
                exec(code_obj, globs, globs)
            elif mode == "file":
                abs_file = os.path.abspath(str(target))
                if not os.path.isfile(abs_file):
                    err_stream.write(
                        f"python: can't open file '{target}': [Errno 2] No such file or directory\n"
                    )
                    exit_code = 2
                else:
                    file_dir = os.path.dirname(abs_file)
                    if file_dir and file_dir not in sys.path:
                        sys.path.insert(0, file_dir)
                    sys.argv = [abs_file] + py_args
                    runpy.run_path(abs_file, run_name="__main__")
            elif mode == "module":
                mod_name = str(target)
                sys.argv = [mod_name] + py_args
                runpy.run_module(mod_name, run_name="__main__", alter_sys=True)
            else:
                err_stream.write(f"Unsupported Python execution mode: {mode}\n")
                exit_code = 2
        except _ExecutionCancelled:
            err_stream.write("Execution cancelled.\n")
            exit_code = 130
        except _ExecutionTimeout:
            err_stream.write(f"Execution timed out after {timeout_seconds}s.\n")
            exit_code = 124
        except SystemExit as se:
            code = se.code
            if code is None:
                exit_code = 0
            elif isinstance(code, int):
                exit_code = code
            else:
                err_stream.write(f"{code}\n")
                exit_code = 1
        except KeyboardInterrupt:
            err_stream.write("KeyboardInterrupt\n")
            exit_code = 130
        except BaseException:
            tb = traceback.format_exc()
            err_stream.write(tb)
            exit_code = 1
        finally:
            sys.settrace(old_trace)
            reset_cancel()
            out_stream.flush()
            err_stream.flush()
            sys.stdout = old_stdout
            sys.stderr = old_stderr
            sys.argv = old_argv
            sys.path[:] = old_path
            _restore_env(old_env)
            try:
                os.chdir(old_cwd)
            except OSError:
                pass

        return int(exit_code)
