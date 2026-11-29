from pathlib import Path
import re
import unittest


APP = Path(__file__).resolve().parents[1]


class RepositoryLayoutTests(unittest.TestCase):
    def test_android_settings_include_existing_modules_once(self):
        settings = (APP / "settings.gradle.kts").read_text(encoding="utf-8")
        modules = re.findall(r'^include\("(:[\w:]+)"\)', settings, re.MULTILINE)
        self.assertTrue({":app", ":core:mqtt", ":feature:map", ":feature:monitor"} <= set(modules))
        self.assertEqual(len(modules), len(set(modules)))
        for module in modules:
            with self.subTest(module=module):
                self.assertTrue(APP.joinpath(*module[1:].split(":"), "build.gradle.kts").is_file())
