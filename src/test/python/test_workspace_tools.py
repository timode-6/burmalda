import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest

file = Path(__file__).resolve().parents[2] / "main/resources/workspace/tools.py"
spec = importlib.util.spec_from_file_location("workspace_tools", file)
tools = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tools)


class WorkspaceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        tools.ROOT = self.root = Path(temp.name) / "session"
        self.root.mkdir()

    def test_edit(self):
        args = dict(path="file", text="привет\n", expected="new")
        tools.run("edit_file", args)
        with self.assertRaises(FileExistsError):
            tools.run("edit_file", args)
        old = json.loads(tools.run("read_file", args))
        self.assertEqual(args["text"], old["text"])
        args.update(expected=old["sha256"], text="edited")
        tools.run("edit_file", args)
        with self.assertRaises(ValueError):
            tools.run("edit_file", args)
        self.assertIn("file", tools.run("list_files", dict(path=".")))

    def test_jail_and_limits(self):
        (self.root / "link").symlink_to(self.root.parent)
        for path in ["../other", "/tmp/file", "link", "link/file"]:
            with self.assertRaises(ValueError):
                tools.run("read_file", dict(path=path))
        (self.root / "big").write_bytes(b"x" * 8193)
        with self.assertRaises(ValueError):
            tools.run("read_file", dict(path="big"))

    def test_scope_and_lazy_skill(self):
        (self.root / "AGENTS.md").write_text("root rules")
        sub = self.root / "sub"
        sub.mkdir()
        (sub / "AGENTS.md").write_text("nested rules")
        result = tools.run("instructions", dict(path="sub/file"))
        self.assertLess(result.index("root rules"), result.index("nested rules"))
        self.assertNotIn("nested", tools.run("instructions", dict(path=".")))
        folder = self.root / ".agents/skills/report"
        folder.mkdir(parents=True)
        (folder / "SKILL.md").write_text("---\nname: report\ndescription: Write reports\n---\nSteps")
        self.assertEqual("report", tools.run("list_skills", {}))
        self.assertIn("Steps", tools.run("load_skill", dict(name="report")))
