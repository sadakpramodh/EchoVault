import tempfile
import unittest
from pathlib import Path

from score import ErrorCounts, error_counts, read_jsonl, score_records


class TranscriptionScoreTest(unittest.TestCase):
    def test_word_errors_count_substitution_insertion_and_deletion(self):
        counts = error_counts("one two three", "one four three extra", words=True)

        self.assertEqual(ErrorCounts(errors=2, reference_units=3), counts)

    def test_unicode_normalization_keeps_indic_marks_and_ignores_punctuation(self):
        counts = error_counts("తెలుగు, भाषा!", "తెలుగు भाषा", words=True)

        self.assertEqual(ErrorCounts(errors=0, reference_units=2), counts)

    def test_character_error_rate_ignores_whitespace_and_punctuation(self):
        counts = error_counts("నమస్కారం!", "నమస్కారం", words=False)

        self.assertEqual(ErrorCounts(errors=0, reference_units=8), counts)

    def test_empty_reference_has_undefined_rate(self):
        counts = error_counts("!!!", "...", words=True)

        self.assertIsNone(counts.rate)

    def test_aggregate_scores_are_reference_weighted(self):
        wer, cer, count = score_records(
            [
                {"reference": "hello world", "hypothesis": "hello"},
                {"reference": "yes", "hypothesis": "yes now"},
            ]
        )

        self.assertEqual(2, count)
        self.assertEqual(ErrorCounts(errors=2, reference_units=3), wer)
        self.assertEqual(ErrorCounts(errors=8, reference_units=13), cer)

    def test_jsonl_requires_both_text_fields(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "results.jsonl"
            path.write_text('{"reference":"hello"}\n', encoding="utf-8")

            with self.assertRaisesRegex(ValueError, "reference and hypothesis"):
                score_records(read_jsonl(path))


if __name__ == "__main__":
    unittest.main()
