"""Dedicated Chromium worker; Playwright sync objects never cross threads."""
from __future__ import annotations
import atexit
from concurrent.futures import ThreadPoolExecutor, TimeoutError as FutureTimeout
import os
import threading
from urllib.parse import urlsplit

class BrowserFetchError(ValueError):
    pass

MAX_BODY = 8 * 1024 * 1024
SEARCH_SELECTOR = 'a[href*="/pokemon-cards/series/"] img'
DETAIL_SELECTOR = '.stats-footer h3 a'
DEFAULT_HOSTS = {'www.pokemon.com', 'pokemon.com', 'assets.pokemon.com', 'images.pokemon.com'}

def allowed_resource(url):
    p = urlsplit(url)
    extra = {h.strip().lower() for h in os.environ.get('CHROMIUM_EXTRA_HOSTS', '').split(',') if h.strip()}
    try:
        return (p.scheme == 'https' and p.hostname in DEFAULT_HOSTS | extra
                and p.port in (None, 443) and not p.username and not p.password)
    except ValueError:
        return False

def expected_selector(url):
    if '/pokemon-cards/series/' in urlsplit(url).path:
        return DETAIL_SELECTOR
    empty = os.environ.get('POKEMON_EMPTY_SELECTOR', '').strip()
    return SEARCH_SELECTOR + (', ' + empty if empty else '')

class ChromiumWorker:
    def __init__(self):
        self.executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix='pokemon-chromium')
        self.slot = threading.BoundedSemaphore(1)
        self.playwright = self.browser = self.context = None
        self.closed = False

    def fetch(self, url, validator):
        validator(url, 'pokemon')
        if not self.slot.acquire(blocking=False):
            raise BrowserFetchError('Chromium is serving another request. Please retry shortly.')
        try:
            future = self.executor.submit(self._fetch, url, validator)
        except Exception:
            self.slot.release()
            raise
        future.add_done_callback(lambda _: self.slot.release())
        try:
            return future.result(timeout=70)
        except FutureTimeout as exc:
            raise BrowserFetchError('Chromium timed out. Please retry shortly.') from exc

    def _start(self):
        if self.browser is not None and self.browser.is_connected():
            return
        self._close()
        try:
            from playwright.sync_api import sync_playwright
            self.playwright = sync_playwright().start()
            self.browser = self.playwright.chromium.launch(headless=True, timeout=20000, chromium_sandbox=True)
            # Chromium uses its own user agent; no unrelated mobile UA is injected.
            self.context = self.browser.new_context(locale='en-GB', viewport={'width': 1280, 'height': 900}, service_workers='block', accept_downloads=False)
            self.context.set_default_timeout(25000)
        except Exception as exc:
            self._close()
            raise BrowserFetchError('Chromium could not start. Install backend requirements and run `python -m playwright install --with-deps chromium`; ensure the Chromium sandbox is supported.') from exc

    def _fetch(self, url, validator):
        self._start()
        from playwright.sync_api import TimeoutError as PlaywrightTimeout
        page = None
        try:
            page = self.context.new_page()
            def guard(route):
                req = route.request
                if not allowed_resource(req.url):
                    route.abort()
                    return
                if req.is_navigation_request() and req.frame == page.main_frame:
                    try:
                        validator(req.url, 'pokemon')
                    except ValueError:
                        route.abort()
                        return
                route.continue_()
            page.route('**/*', guard)
            page.on('popup', lambda popup: popup.close())
            response = page.goto(url, wait_until='domcontentloaded', timeout=20000)
            if response is None:
                raise BrowserFetchError('Pokémon did not return a document')
            page.wait_for_selector(expected_selector(url), state='attached', timeout=25000)
            final = validator(page.url, 'pokemon')
            html = page.content().encode('utf-8')
            if len(html) > MAX_BODY:
                raise BrowserFetchError('Rendered Pokémon page is too large')
            return html, 'text/html; charset=utf-8', final
        except PlaywrightTimeout as exc:
            raise BrowserFetchError('Pokémon card content did not load in Chromium. A browser challenge may still require human verification, or the layout/results may differ. No challenge bypass is attempted.') from exc
        except BrowserFetchError:
            raise
        except Exception as exc:
            raise BrowserFetchError('Chromium could not retrieve the Pokémon card page. Please retry.') from exc
        finally:
            if page is not None:
                try:
                    page.close()
                except Exception:
                    pass

    def _close(self):
        for obj in (self.context, self.browser):
            if obj is not None:
                try:
                    obj.close()
                except Exception:
                    pass
        if self.playwright is not None:
            try:
                self.playwright.stop()
            except Exception:
                pass
        self.context = self.browser = self.playwright = None

    def shutdown(self):
        if self.closed:
            return
        self.closed = True
        try:
            self.executor.submit(self._close).result(timeout=10)
        except Exception:
            pass
        self.executor.shutdown(wait=False, cancel_futures=True)

_worker = None
_worker_lock = threading.Lock()

def fetch_html(url, validator):
    global _worker
    with _worker_lock:
        if _worker is None:
            _worker = ChromiumWorker()
    return _worker.fetch(url, validator)

def shutdown():
    with _worker_lock:
        if _worker is not None:
            _worker.shutdown()

atexit.register(shutdown)
