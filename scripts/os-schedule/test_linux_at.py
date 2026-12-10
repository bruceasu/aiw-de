import datetime
import io
import subprocess
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

import linux_at
import manage


class LinuxAtTest(unittest.TestCase):
    @patch("linux_at.subprocess.run")
    def test_submit_absolute_minute_and_quoted_script(self, run):
        when = datetime.datetime(2099, 3, 5, 7, 15)
        linux_at.create("backup", when, "/opt/night jobs/backup.sh")
        args, options = run.call_args
        self.assertEqual(args[0], ["at", "-q", "j", "-t", "209903050715"])
        self.assertEqual(options["input"], "# aiwde-tools-at:backup\nexec '/opt/night jobs/backup.sh'\n")
        self.assertNotIn("DATABASE_PASSWORD", options["env"])

    @patch("linux_at.subprocess.run")
    def test_only_owned_queue_entries_are_exposed(self, run):
        run.side_effect = [subprocess.CompletedProcess([], 0, b"12 Thu ...\n15 Fri ...\n"),
                           subprocess.CompletedProcess([], 0, b"# aiwde-tools-at:backup\nexec /backup.sh\n"),
                           subprocess.CompletedProcess([], 0, b"exec /unrelated.sh\n")]
        self.assertEqual(list(linux_at.pending()), [("backup", "12", "12 Thu ...")])

    @patch("manage.WINDOWS", False)
    @patch("manage.shutil.which", side_effect=lambda cmd: cmd == "atq")
    @patch("linux_at.pending", return_value=[("report", "48", "48 Tue ...")])
    @patch("manage.native")
    def test_list_and_cancel_without_crontab(self, native, pending, which):
        output = io.StringIO()
        with redirect_stdout(output):
            manage.manage("list", [])
        self.assertIn("report", output.getvalue())
        manage.manage("delete", ["report"])
        native.assert_called_once_with(["atrm", "48"])

    def test_past_time_rejected(self):
        with self.assertRaises(ValueError):
            linux_at.create("backup", datetime.datetime(2020, 1, 1), "/opt/backup.sh")
