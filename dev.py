"""WorkPilot 本地开发入口。只在显式启动时监听源码，不改变生产服务的启动方式。"""

import argparse
import multiprocessing
import os
import sys
import shutil
import subprocess
from pathlib import Path
from threading import Event, Thread

try:
    from watchfiles import PythonFilter, watch
except ImportError:
    raise SystemExit("请使用已安装 ai-service/requirements.txt 的 Python 环境运行开发服务。") from None

ROOT = Path(__file__).resolve().parent
BACKEND = ROOT / "backend"
RELOAD_FILE = "workpilot-reload.trigger"


def watch_backend(maven: str, stop: Event) -> None:
    """用 maven 编译变动的后端源码和资源，收到 stop 后退出，无返回值。"""
    # 只监听源码，避免编译产物再次触发编译。短时间内连续保存合并为一次构建。
    for _ in watch(BACKEND / "src/main", stop_event=stop, step=350):
        print("[dev] 后端文件已修改，正在编译…", flush=True)
        build = subprocess.run([maven, "-q", "-Pdev", "compile"], cwd=BACKEND)
        if build.returncode:
            print("[dev] 编译失败，修正并保存后自动重试。", flush=True)
            continue
        # DevTools 只在收到完整编译的信号后重启，避免加载半更新的类。
        (BACKEND / "target/classes" / RELOAD_FILE).touch()


def run_backend(port: int) -> int:
    """在指定 port 启动 Spring Boot 和源码监听，返回 Maven 退出码。"""
    maven = shutil.which("mvn")
    if not maven:
        raise SystemExit("未找到 Maven，请检查 PATH。")

    stop = Event()
    watcher = Thread(target=watch_backend, args=(maven, stop), daemon=True)
    watcher.start()
    try:
        args = f"--server.port={port} --spring.devtools.restart.trigger-file={RELOAD_FILE}"
        return subprocess.run(
            [maven, "-Pdev", "spring-boot:run", f"-Dspring-boot.run.arguments={args}"], cwd=BACKEND,
        ).returncode
    finally:
        stop.set()
        watcher.join(timeout=2)


def serve_ai(port: int, stop) -> None:
    """在子进程的 port 上运行 Uvicorn，收到父进程的 stop 事件后关闭服务，无返回值。"""
    import uvicorn

    os.chdir(ROOT / "ai-service")
    sys.path.insert(0, str(Path.cwd()))
    server = uvicorn.Server(uvicorn.Config("app.main:app", host="127.0.0.1", port=port))

    def request_shutdown() -> None:
        """等待重载通知，让 Uvicorn 执行应用的关闭流程。无入参和返回值。"""
        stop.wait()
        server.should_exit = True

    Thread(target=request_shutdown, daemon=True).start()
    server.run()


def run_ai(port: int) -> None:
    """监听 app 下的 Python 文件，在指定 port 串行替换服务进程，无返回值。"""
    # Windows 终端不一定能传递 Ctrl+C，使用进程间事件通知退出，避免旧进程一直占用端口。
    ctx = multiprocessing.get_context("spawn")
    changes = watch(ROOT / "ai-service/app", watch_filter=PythonFilter(), step=350)
    while True:
        stop = ctx.Event()
        worker = ctx.Process(target=serve_ai, args=(port, stop))
        worker.start()
        try:
            next(changes)
            print("[dev] AI 代码已修改，正在重载…", flush=True)
        finally:
            stop.set()
            worker.join(timeout=10)
            if worker.is_alive():
                worker.terminate()
                worker.join()
            worker.close()


def main() -> int:
    """读取命令行的服务名和可选端口，启动对应开发服务，返回退出码。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("service", choices=["ai", "backend"])
    parser.add_argument("--port", type=int, help="覆盖开发端口，AI 默认 8001，后端默认 8080")
    args = parser.parse_args()
    if args.service == "backend":
        return run_backend(args.port or 8080)
    run_ai(args.port or 8001)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except KeyboardInterrupt:
        pass
