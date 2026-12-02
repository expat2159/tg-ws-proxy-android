"""Lifecycle adapter for running Flowseal's proxy in an Android service."""

import asyncio
import logging
import threading

from proxy.config import proxy_config, stop_cfproxy_domain_refresh
from proxy.tg_ws_proxy import _run


class Runner:
    def __init__(self):
        self._lock = threading.Lock()
        self._stop_requested = False
        self._loop = None
        self._stop_event = None

    def run(self, port, secret, session):
        proxy_config.host = "127.0.0.1"
        proxy_config.port = port
        proxy_config.secret = secret

        # Upstream INFO logs include the local proxy secret and connection link.
        logging.getLogger("tg-mtproto-proxy").setLevel(logging.WARNING)
        try:
            asyncio.run(self._serve(session))
        finally:
            stop_cfproxy_domain_refresh()

    async def _serve(self, session):
        with self._lock:
            if self._stop_requested or session.isStopping():
                return
            self._loop = asyncio.get_running_loop()
            self._stop_event = asyncio.Event()
        try:
            await _run(self._stop_event, on_listening=session.onListening)
        finally:
            with self._lock:
                self._loop = None
                self._stop_event = None

    def stop(self):
        with self._lock:
            self._stop_requested = True
            if self._loop is not None:
                self._loop.call_soon_threadsafe(self._stop_event.set)
