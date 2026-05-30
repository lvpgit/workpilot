from unittest import TestCase

from app.tools.current_time import get_current_time


class CurrentTimeToolTest(TestCase):
    def test_get_current_time_uses_default_timezone(self):
        result = get_current_time.invoke({})

        self.assertEqual("Asia/Shanghai", result["timezone"])
        self.assertIn("+08:00", result["current_time"])

    def test_get_current_time_rejects_invalid_timezone(self):
        with self.assertRaisesRegex(ValueError, "无效时区"):
            get_current_time.invoke({"timezone": "invalid/timezone"})
