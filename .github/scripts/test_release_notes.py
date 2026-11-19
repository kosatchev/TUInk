#!/usr/bin/env python3
"""Check publication links against an isolated source tree, without GitHub writes."""
from pathlib import Path
import tempfile
import unittest
from render_release_notes import render


class ReleaseNotesTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / 'docs/releases/1.0.0.md'
        for name in ['docs/releases/1.0.0.md', 'docs/releases/0.9.0.md', 'docs/assets/a (b).png', 'README.md']:
            p = self.root / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text('fixture')

    def render(self, text):
        return render(text, source=self.source, root=self.root, repo='owner/project', ref='a' * 40)

    def test_relative_documents_use_the_release_commit_and_source_directory(self):
        self.assertEqual('[previous](https://github.com/owner/project/blob/' + 'a' * 40 + '/docs/releases/0.9.0.md)',
                         self.render('[previous](0.9.0.md)'))

    def test_image_bytes_use_raw_url_and_encoded_path(self):
        self.assertIn('https://raw.githubusercontent.com/owner/project/' + 'a' * 40 + '/docs/assets/a%20%28b%29.png',
                      self.render('![demo](<../assets/a (b).png>)'))

    def test_reference_links_and_titles_are_preserved(self):
        result = self.render('[guide][readme]\n\n[readme]: ../../README.md#build "Build guide"\n')
        self.assertIn('/README.md#build "Build guide"', result)
        self.assertTrue(result.startswith('[guide][readme]'))

    def test_nested_parentheses_in_destinations(self):
        self.assertIn('/docs/assets/a%20%28b%29.png', self.render('![demo](../assets/a%20(b).png)'))

    def test_code_fences_inline_code_and_external_urls_are_unchanged(self):
        text = '```md\n[example](missing.md)\n```\n`[code](missing.md)`\n[web](https://example.org/a)\n[here](#packages)\n'
        self.assertEqual(text, self.render(text))

    def test_directory_link_uses_tree(self):
        self.assertIn('/tree/' + 'a' * 40 + '/docs', self.render('[docs](../)'))

    def test_missing_and_outside_targets_are_rejected(self):
        for text in ['[bad](missing.md)', '[bad](../../../outside.md)']:
            with self.subTest(text=text), self.assertRaises(ValueError):
                self.render(text)

    def test_html_resource_links_are_rejected_instead_of_silently_left_relative(self):
        with self.assertRaises(ValueError):
            self.render('<img src="../assets/a.png">')


if __name__ == '__main__':
    unittest.main()
