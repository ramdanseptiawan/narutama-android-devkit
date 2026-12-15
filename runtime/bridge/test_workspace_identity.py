import tempfile
import unittest
from pathlib import Path

from devkitd import workspace_identity


class WorkspaceIdentityTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.root / "build.gradle").write_text('applicationId "com.example.app"')
        self.strings = self.root / "src/main/res/values/strings.xml"
        self.strings.parent.mkdir(parents=True)

    def test_reads_formatted_label_and_builtin_entities(self):
        self.strings.write_text('<resources><string name="app_name">A &amp; <b>B</b></string></resources>')
        self.assertEqual(workspace_identity(self.root), ("A & B", "com.example.app"))

    def test_rejects_doctype_without_losing_application_id(self):
        self.strings.write_text(
            '<!DOCTYPE resources [<!ENTITY label "unexpected">]>'
            '<resources><string name="app_name">&label;</string></resources>'
        )
        self.assertEqual(workspace_identity(self.root), (None, "com.example.app"))
