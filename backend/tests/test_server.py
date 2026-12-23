import sys
import subprocess
import unittest
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0, str(Path(__file__).parents[1]))
import server as s

class ParsingTests(unittest.TestCase):
    def setUp(self): s.CACHE.clear()
    def test_number_prefix_and_zeroes(self):
        self.assertEqual(s.number_parts('TG05 / TG30'),('TG05','TG30'))
        self.assertEqual(s.number_parts('025/198'),('025','198'))
        self.assertEqual(s.number_parts('SWSH020'),('SWSH020',None))
    def test_bad_number(self):
        with self.assertRaises(s.SourceError): s.number_parts('not a number')
    def test_set_and_html_from_same_block(self):
        html='<h1>Pikachu</h1><div class="stats-footer"><div><h3><a href="/set">Example Set</a></h3><span><b>025</b>/198</span></div><div><span>Artist Name</span></div></div>'
        r=s.pokemon_detail(html,s.POKEMON+'/uk/pokemon-tcg/pokemon-cards/series/test/25/')
        self.assertEqual(r['set'],'Example Set');self.assertEqual(r['number'],'025');self.assertEqual(r['numberHtml'],'<b>025</b>/198')
    def test_ambiguous_footer_fails(self):
        block='<div><h3><a>S</a></h3><span>1/2</span></div>'
        with self.assertRaises(s.SourceError): s.pokemon_detail('<div class="stats-footer">'+block*2+'</div>',s.POKEMON)
    def test_missing_footer_fails(self):
        with self.assertRaises(s.SourceError): s.pokemon_detail('<h1>Challenge</h1>',s.POKEMON)
    def test_pokemon_images_and_pagination(self):
        html='<a href="/uk/pokemon-tcg/pokemon-cards/series/test/1/"><img alt="Card" src="https://assets.pokemon.com/a.png"></a><a rel="next" href="?page=2">Next</a>'
        r=s.pokemon_search(html,s.POKEMON+'/uk/pokemon-tcg/pokemon-cards')
        self.assertEqual(len(r['cards']),1);self.assertTrue(r['next'].endswith('?page=2'))
    def test_results_need_detail_selection(self):
        html='<table id="games_table"><tr><td class="title"><a href="/game/pokemon-example/pikachu-25">Pikachu #25</a></td><td class="console">Example</td></tr></table>'
        r=s.price_search(html,s.PRICE+'/search-products')
        self.assertEqual(r[0]['set'],'Example');self.assertEqual(r[0]['url'],s.PRICE+'/game/pokemon-example/pikachu-25')
    def test_direct_product_response(self):
        html='<h1>Pikachu</h1><div id="full-prices"><table></table></div>'
        self.assertEqual(s.price_search(html,s.PRICE+'/game/example/pikachu')[0]['name'],'Pikachu')
    def test_all_grades_preserved(self):
        html='<h1>Card</h1><div id="full-prices"><table><tr><td>Ungraded</td><td>$1,234.56</td></tr><tr><td>TAG 10</td><td>-</td></tr><tr><td>BGS 10 Black</td><td>$7.00</td></tr></table></div>'
        r=s.prices(html,s.PRICE+'/game/example/card')
        self.assertEqual(len(r['prices']),3);self.assertFalse(r['prices'][1]['available']);self.assertEqual(r['prices'][0]['price'],'$1,234.56')
    def test_unexpected_table_fails(self):
        with self.assertRaises(s.SourceError): s.prices('<div id="full-prices"><table><tr><td>Grade</td></tr></table></div>',s.PRICE)
    def test_missing_table_fails(self):
        with self.assertRaises(s.SourceError): s.prices('<html>Search</html>',s.PRICE)
    def test_host_and_scheme_validation(self):
        for url in ('http://www.pricecharting.com/game/a/b','https://www.pricecharting.com.evil.test/game/a/b','https://127.0.0.1/game/a/b','https://user@www.pricecharting.com/game/a/b','https://www.pricecharting.com:8080/game/a/b'):
            with self.assertRaises(s.SourceError): s.validate_url(url,'price')
    def test_challenge_even_with_http_200(self):
        response=subprocess.CompletedProcess([],0,b'<script src="/_Incapsula_Resource"></script>\n200\n\ntext/html',b'')
        with patch.object(s.subprocess,'run',return_value=response):
            with self.assertRaisesRegex(s.SourceError,'challenge'): s.fetch(s.PRICE+'/game/a/b','price')
    def test_redirect_host_validated(self):
        response=subprocess.CompletedProcess([],0,b'\n302\nhttps://127.0.0.1/private\ntext/html',b'')
        with patch.object(s.subprocess,'run',return_value=response):
            with self.assertRaises(s.SourceError): s.fetch(s.PRICE+'/game/a/b','price')
    def test_curl_headers_and_no_shell(self):
        response=subprocess.CompletedProcess([],0,b'<h1>OK</h1>\n200\n\ntext/html',b'')
        with patch.object(s.subprocess,'run',return_value=response) as mock:
            s.fetch(s.PRICE+'/game/a/b','price')
            self.assertIn(s.USER_AGENT,mock.call_args.args[0]);self.assertIn('--compressed',mock.call_args.args[0]);self.assertNotIn('shell',mock.call_args.kwargs)
    def test_search_uses_numerator_and_encoding(self):
        with patch.object(s,'fetch',return_value=(b'<table id="games_table"></table>','text/html',s.PRICE+'/search-products')) as mock:
            s.route('/prices/search',{'name':["Farfetch'd & Co"],'number':['TG05/TG30']})
            from urllib.parse import parse_qs,urlsplit
            self.assertEqual(parse_qs(urlsplit(mock.call_args.args[0]).query)['q'][0],"Farfetch'd & Co TG05")
if __name__=='__main__': unittest.main()
