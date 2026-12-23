import sys
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch
sys.path.insert(0,str(Path(__file__).parents[1]))
import chromium_fetch as c
import server as s
from playwright.sync_api import TimeoutError as PlaywrightTimeout
SEARCH=s.POKEMON+'/uk/pokemon-tcg/pokemon-cards?cardName=Pikachu'
DETAIL=s.POKEMON+'/uk/pokemon-tcg/pokemon-cards/series/test/25/'

class ChromiumTests(unittest.TestCase):
    def setUp(self): s.CACHE.clear()
    def test_html_dispatches_to_browser_and_caches(self):
        expected=(b'<html>rendered</html>','text/html',SEARCH)
        with patch.object(c,'fetch_html',return_value=expected) as mock:
            self.assertEqual(s.fetch(SEARCH,'pokemon'),expected);self.assertEqual(s.fetch(SEARCH,'pokemon'),expected)
            mock.assert_called_once_with(SEARCH,s.validate_url)
    def test_browser_failure_is_not_cached(self):
        with patch.object(c,'fetch_html',side_effect=c.BrowserFetchError('challenge')):
            with self.assertRaisesRegex(s.SourceError,'challenge'): s.fetch(SEARCH,'pokemon')
        self.assertNotIn(SEARCH,s.CACHE)
    def test_expected_content(self):
        self.assertEqual(c.expected_selector(DETAIL),c.DETAIL_SELECTOR);self.assertIn('/pokemon-cards/series/',c.expected_selector(SEARCH))
    def test_empty_result_selector_is_explicit(self):
        with patch.dict(c.os.environ,{'POKEMON_EMPTY_SELECTOR':'.verified-empty-message'}):
            self.assertTrue(c.expected_selector(SEARCH).endswith(', .verified-empty-message'))
    def test_browser_resource_allowlist(self):
        self.assertTrue(c.allowed_resource('https://assets.pokemon.com/a.png'))
        for url in ('http://www.pokemon.com/a','https://localhost/a','https://127.0.0.1/a','https://www.pokemon.com.evil.test/a','https://www.pokemon.com:8080/a'):
            self.assertFalse(c.allowed_resource(url))
        with patch.dict(c.os.environ,{'CHROMIUM_EXTRA_HOSTS':'cdn.example.test'}):
            self.assertTrue(c.allowed_resource('https://cdn.example.test/script.js'))
    def make_worker(self):
        worker=c.ChromiumWorker();worker._start=MagicMock();worker.context=MagicMock()
        page=worker.context.new_page.return_value;page.url=DETAIL
        page.content.return_value='<div class="stats-footer"><h3><a>Set</a></h3></div>'
        self.addCleanup(worker.executor.shutdown,wait=False)
        return worker,page
    def test_waits_for_rendered_content_and_closes_page(self):
        worker,page=self.make_worker();result=worker._fetch(DETAIL,s.validate_url)
        self.assertIn(b'stats-footer',result[0]);page.wait_for_selector.assert_called_once_with(c.DETAIL_SELECTOR,state='attached',timeout=25000);page.close.assert_called_once()
    def test_timeout_becomes_explicit_source_error(self):
        worker,page=self.make_worker();page.wait_for_selector.side_effect=PlaywrightTimeout('timeout')
        with self.assertRaisesRegex(c.BrowserFetchError,'human verification'): worker._fetch(DETAIL,s.validate_url)
        page.close.assert_called_once()
    def test_browser_guard_blocks_unapproved_navigation(self):
        worker,page=self.make_worker();worker._fetch(DETAIL,s.validate_url)
        guard=page.route.call_args.args[1];route=MagicMock()
        route.request.url='https://www.pokemon.com/not-a-card';route.request.is_navigation_request.return_value=True;route.request.frame=page.main_frame
        guard(route);route.abort.assert_called_once();route.continue_.assert_not_called()
    def test_busy_worker_rejects_without_unbounded_queue(self):
        worker,page=self.make_worker();worker.slot.acquire()
        try:
            with self.assertRaisesRegex(c.BrowserFetchError,'another request'): worker.fetch(SEARCH,s.validate_url)
        finally: worker.slot.release()
if __name__=='__main__': unittest.main()
