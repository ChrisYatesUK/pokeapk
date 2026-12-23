"""Card Lens adapter: Chromium for Pokémon HTML; cURL for prices and images."""
from __future__ import annotations
import hmac
import json
import os
import re
import subprocess
import threading
import time
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlencode, urljoin, urlsplit, parse_qs
from bs4 import BeautifulSoup

USER_AGENT = 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36'
BROWSER_ARGS = ['--user-agent', USER_AGENT, '--header', 'Accept: text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8', '--header', 'Accept-Language: en-GB,en;q=0.9', '--header', 'Upgrade-Insecure-Requests: 1', '--compressed']
POKEMON = 'https://www.pokemon.com'
PRICE = 'https://www.pricecharting.com'
MAX_BODY = 8 * 1024 * 1024
SLOTS = threading.BoundedSemaphore(4)
CACHE = {}
LOCK = threading.Lock()
TOKEN = os.environ.get('API_TOKEN', '')

class SourceError(ValueError):
    pass

def validate_url(url, kind):
    p = urlsplit(url)
    allowed = {'pokemon': {'www.pokemon.com', 'pokemon.com'}, 'price': {'www.pricecharting.com'}, 'image': {'assets.pokemon.com', 'www.pokemon.com', 'images.pokemon.com'}}[kind]
    if p.scheme != 'https' or p.hostname not in allowed or p.username or p.password or p.port not in (None, 443):
        raise SourceError('Unsupported source URL')
    if kind == 'pokemon' and not p.path.startswith('/uk/pokemon-tcg/pokemon-cards'):
        raise SourceError('Expected a UK Pokémon card URL')
    if kind == 'price' and not p.path.startswith(('/game/', '/search-products')):
        raise SourceError('Expected a PriceCharting product or search URL')
    return url

def cache_result(url, result):
    with LOCK:
        if len(CACHE) >= 32:
            CACHE.pop(next(iter(CACHE)))
        CACHE[url] = (time.monotonic() + 300, result)
    return result

def fetch(url, kind):
    validate_url(url, kind)
    with LOCK:
        cached = CACHE.get(url)
        if cached and cached[0] > time.monotonic():
            return cached[1]
    if kind == 'pokemon':
        from chromium_fetch import fetch_html, BrowserFetchError
        try:
            result = fetch_html(url, validate_url)
        except BrowserFetchError as exc:
            raise SourceError(str(exc)) from exc
        return cache_result(url, result)
    original = url
    with SLOTS:
        for _ in range(5):
            # No shell; validate each redirect rather than allowing arbitrary redirects.
            args = ['curl', '--silent', '--show-error', '--proto', '=https', '--connect-timeout', '8', '--max-time', '25', '--max-filesize', str(MAX_BODY), *BROWSER_ARGS, '--write-out', '\n%{http_code}\n%{redirect_url}\n%{content_type}', '--url', url]
            try:
                proc = subprocess.run(args, capture_output=True, timeout=30)
            except (subprocess.TimeoutExpired, OSError) as exc:
                raise SourceError('Source request failed or timed out') from exc
            if proc.returncode:
                raise SourceError('Source request failed; try again later')
            parts = proc.stdout.rsplit(b'\n', 3)
            if len(parts) != 4:
                raise SourceError('Invalid upstream response')
            body, code, redirect, content_type = parts
            if len(body) > MAX_BODY:
                raise SourceError('Source response too large')
            status = int(code)
            if status in (301, 302, 303, 307, 308):
                url = validate_url(urljoin(url, redirect.decode()), kind)
                continue
            if status != 200:
                raise SourceError(f'Source returned HTTP {status}')
            if kind == 'image':
                if not content_type.decode().startswith('image/') or 'svg' in content_type.decode():
                    raise SourceError('Expected a raster card image')
            else:
                low = body.decode('utf-8', 'replace').lower()
                if any(marker in low for marker in ('_incapsula_resource', 'cf-chl-', 'verify you are human', 'captcha-delivery')):
                    raise SourceError('Source browser challenge: headers alone cannot retrieve this page. Retry later or use an authorised data source.')
            return cache_result(original, (body, content_type.decode(), url))
    raise SourceError('Too many upstream redirects')

def soup(html):
    return BeautifulSoup(html, 'html.parser')

def number_parts(text):
    match = re.search(r'\b([A-Za-z]*\d+)\s*/\s*([A-Za-z]*\d+)\b', text)
    if match:
        return match.group(1), match.group(2)
    if re.fullmatch(r'[A-Za-z]*\d+', text.strip()):
        return text.strip(), None
    raise SourceError('Collector number missing or ambiguous')

def pokemon_search(html, base):
    doc = soup(html)
    result = {}
    for a in doc.select('a[href]'):
        href = urljoin(base, a['href'])
        if '/pokemon-cards/series/' not in urlsplit(href).path:
            continue
        try:
            validate_url(href, 'pokemon')
        except SourceError:
            continue
        img = a.find('img')
        if not img:
            continue
        image = urljoin(base, img.get('src') or img.get('data-src') or '')
        try:
            validate_url(image, 'image')
        except SourceError:
            image = ''
        result[href] = {'url': href, 'name': img.get('alt') or a.get_text(' ', strip=True) or 'Card', 'imageUrl': image}
    nxt = doc.select_one('a[rel~=next]')
    next_url = urljoin(base, nxt['href']) if nxt and nxt.get('href') else ''
    if next_url:
        validate_url(next_url, 'pokemon')
    return {'cards': list(result.values()), 'next': next_url}

def pokemon_detail(html, url):
    doc = soup(html)
    footer = doc.select_one('.stats-footer')
    if footer is None:
        raise SourceError('Pokémon card layout unavailable: stats-footer missing')
    matches = []
    for anchor in footer.select('h3 a'):
        parent = anchor.parent.parent
        for span in parent.find_all('span', recursive=False):
            try:
                num, den = number_parts(span.get_text(' ', strip=True))
                matches.append((anchor, span, num, den))
            except SourceError:
                pass
    if len(matches) != 1:
        raise SourceError('Set/number structure changed or is ambiguous')
    anchor, span, num, den = matches[0]
    title = doc.select_one('h1')
    return {'name': title.get_text(' ', strip=True) if title else '', 'url': url,
            'set': anchor.get_text(' ', strip=True), 'setUrl': urljoin(url, anchor.get('href', '')),
            'numberHtml': span.decode_contents(), 'numberText': span.get_text(' ', strip=True),
            'number': num, 'denominator': den}

def price_search(html, url):
    doc = soup(html)
    if doc.select_one('#full-prices table'):
        title = doc.select_one('h1')
        return [{'url': url, 'name': title.get_text(' ', strip=True) if title else 'Product', 'set': ''}]
    results = {}
    for row in doc.select('#games_table tr'):
        a = row.select_one('td.title a[href]')
        if not a:
            continue
        href = urljoin(url, a['href'])
        validate_url(href, 'price')
        console = row.select_one('td.console')
        results[href] = {'url': href, 'name': a.get_text(' ', strip=True), 'set': console.get_text(' ', strip=True) if console else ''}
    return list(results.values())

def prices(html, url):
    doc = soup(html)
    table = doc.select_one('#full-prices table')
    if table is None:
        raise SourceError('Full price guide missing; select a product detail page')
    result = []
    for tr in table.select('tr'):
        cells = tr.find_all('td', recursive=False)
        if not cells:
            continue
        if len(cells) != 2:
            raise SourceError('Unexpected price table layout')
        label, raw = (x.get_text(' ', strip=True) for x in cells)
        if not label or not raw:
            raise SourceError('Incomplete price row')
        result.append({'grade': label, 'price': raw, 'available': raw not in ('-', '—', 'N/A')})
    if not result:
        raise SourceError('Price guide contains no rows')
    title = doc.select_one('h1')
    return {'title': title.get_text(' ', strip=True) if title else 'Price guide', 'url': url,
            'prices': result, 'retrievedAt': datetime.now(timezone.utc).isoformat(),
            'currencyNote': 'Currency symbols as shown by source; no conversion applied.', 'parserVersion': 1}

def require_text(query, key, limit=200):
    value = query.get(key, [''])[0].strip()
    if not value or len(value) > limit:
        raise SourceError(f'Missing or invalid {key}')
    return value

def route(path, query):
    if path == '/health':
        return {'status': 'ok', 'version': 1}
    if path == '/pokemon/search':
        if query.get('page', [''])[0]:
            url = validate_url(require_text(query, 'page', 2000), 'pokemon')
        else:
            params = {'cardName': require_text(query, 'name'), 'cardText': '', 'evolvesFrom': '', 'simpleSubmit': '', 'hitPointsMin': '0', 'hitPointsMax': '340', 'retreatCostMin': '0', 'retreatCostMax': '5', 'totalAttackCostMin': '0', 'totalAttackCostMax': '5', 'particularArtist': ''}
            url = POKEMON + '/uk/pokemon-tcg/pokemon-cards?' + urlencode(params)
        body, _, final = fetch(url, 'pokemon')
        return pokemon_search(body, final)
    if path == '/pokemon/card':
        body, _, final = fetch(require_text(query, 'url', 2000), 'pokemon')
        return pokemon_detail(body, final)
    if path == '/prices/search':
        name, number = require_text(query, 'name'), require_text(query, 'number', 40)
        num, _ = number_parts(number)
        url = PRICE + '/search-products?' + urlencode({'type': 'prices', 'q': name + ' ' + num, 'go': 'Go'})
        body, _, final = fetch(url, 'price')
        return {'products': price_search(body, final)}
    if path == '/prices/card':
        body, _, final = fetch(require_text(query, 'url', 2000), 'price')
        return prices(body, final)
    raise SourceError('Unknown endpoint')

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if TOKEN and not hmac.compare_digest(self.headers.get('Authorization', ''), 'Bearer ' + TOKEN):
            self.send_json(401, {'error': 'Backend token missing or incorrect'})
            return
        p = urlsplit(self.path)
        try:
            query = parse_qs(p.query)
            if p.path == '/image':
                body, mime, _ = fetch(require_text(query, 'url', 2000), 'image')
                self.send_response(200)
                self.send_header('Content-Type', mime)
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            else:
                self.send_json(200, route(p.path, query))
        except (SourceError, ValueError) as exc:
            self.send_json(502, {'error': str(exc)})
        except Exception:
            self.send_json(500, {'error': 'Unexpected server error'})
    def send_json(self, status, payload):
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)
    def log_message(self, fmt, *args):
        pass

if __name__ == '__main__':
    host = os.environ.get('HOST', '127.0.0.1')
    if host not in ('127.0.0.1', 'localhost', '::1') and not TOKEN:
        raise SystemExit('Set API_TOKEN before binding beyond loopback')
    print(f'Card Lens backend listening on {host}:8080', flush=True)
    http_server = ThreadingHTTPServer((host, 8080), Handler)
    try:
        http_server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        http_server.server_close()
        import chromium_fetch
        chromium_fetch.shutdown()
