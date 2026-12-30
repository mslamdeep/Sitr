"""Contract between the download page, desktop update checks and packaged phone app."""
from html.parser import HTMLParser
import json
from pathlib import Path
import re
import unittest

import embedded_android as bundle
from build import VERSION
from sitr.i18n import LANGUAGES

ROOT = Path(__file__).resolve().parents[2]


class PublicPage(HTMLParser):
    def __init__(self, filename):
        super().__init__()
        self.keys = set()
        self.downloads = []
        self.languages = []
        self.ids = []
        self.versions = []
        self.links = []
        self.source = (ROOT / filename).read_text('utf-8')
        self.feed(self.source)
        self.close()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        self.keys.update(attrs[k] for k in ('data-label', 'data-t') if k in attrs)
        if 'id' in attrs:
            self.ids.append(attrs['id'])
        if 'data-android' in attrs:
            self.versions.append((attrs.get('id'), attrs['data-android']))
        if tag == 'option':
            self.languages.append(attrs['value'])
        if tag == 'a' and 'href' in attrs:
            link = attrs['href']
            self.links.append(link)
            if '/releases/download/' in link:
                self.downloads.append((attrs.get('id'), link))


class DownloadTests(unittest.TestCase):
    def test_public_desktop_downloads_and_version_detection(self):
        page = PublicPage('index.html')
        policies = PublicPage('policies.html')
        readme = (ROOT / 'README.md').read_text('utf-8')
        android, digest = bundle.release(ROOT / 'activator/releases.csv')
        win = (ROOT / 'activator/src/ui/Assistant.cs').read_text('utf-8')
        version = re.search(r'AssemblyVersion\("(\d+\.\d+\.\d+)\.0"\)', win)[1]
        url = f'https://github.com/mslamdeep/Sitr/releases/download/windows-v{version}/Sitr-Activator.exe'
        self.assertEqual(page.downloads, [('windows', url), ('linux', bundle.PACKAGE)])
        self.assertIn('linux-v' + VERSION.replace('~', '-') + '/', bundle.PACKAGE)
        self.assertEqual(page.versions, [('windows', android)])
        self.assertEqual(page.source.count('data-android='), 1)
        self.assertEqual(page.source.count(url), 1)
        self.assertRegex(bundle.PACKAGE_SHA256, r'^[A-F0-9]{64}$')
        for link in (url, bundle.PACKAGE):
            self.assertIn(link, readme)
        for sha in (digest, bundle.PACKAGE_SHA256):
            self.assertEqual(policies.source.count(sha), 2)
        for text in (readme, page.source, policies.source):
            self.assertNotRegex(text, r'(?i)\.apk\b|android-beta\.svg')
        for document in (page, policies):
            self.assertEqual(len(set(document.ids)), len(document.ids))
            for link in document.links:
                if link.startswith('#'):
                    self.assertIn(link[1:], document.ids)
                if link.startswith('policies.html#'):
                    self.assertIn(link.split('#')[1], policies.ids)

    def test_all_languages_offer_the_same_installation_path(self):
        page = PublicPage('index.html')
        self.assertEqual(page.languages, list(LANGUAGES))
        keys = page.keys | {'title', 'copied'}
        for lang in page.languages[1:]:
            with self.subTest(lang=lang):
                data = json.loads((ROOT / 'site/i18n' / (lang + '.json')).read_text('utf-8'))
                self.assertEqual(set(data), keys)
                self.assertTrue(all(isinstance(s, str) and s.strip() for s in data.values()))
                self.assertIn(bundle.ANDROID[1], data['included'])
                self.assertNotIn('.apk', ' '.join(data.values()).lower())
