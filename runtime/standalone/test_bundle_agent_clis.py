import unittest

from bundle_agent_clis import ARTIFACTS, HttpsRedirectHandler, require_https


class AgentDownloadTest(unittest.TestCase):
    def test_all_pinned_sources_use_https(self):
        for url, _ in ARTIFACTS.values():
            with self.subTest(url=url):
                require_https(url)

    def test_rejects_unsafe_sources_and_redirects(self):
        handler = HttpsRedirectHandler()
        for url in ("file:///tmp/tool", "http://example.org", "https://", "https://user@example.org"):
            with self.subTest(url=url):
                with self.assertRaises(ValueError):
                    require_https(url)
                with self.assertRaises(ValueError):
                    handler.redirect_request(None, None, 302, "", {}, url)
