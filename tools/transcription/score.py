#!/usr/bin/env python3
"""Score transcript hypotheses from JSON Lines using Unicode-aware WER and CER."""

from __future__ import annotations

import argparse
import json
import sys
import unicodedata
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable


@dataclass(frozen=True)
class ErrorCounts:
    errors: int
    reference_units: int

    @property
    def rate(self) -> float | None:
        if self.reference_units == 0:
            return None
        return self.errors / self.reference_units


def normalize(text: str) -> str:
    folded = unicodedata.normalize("NFKC", text).casefold()
    normalized: list[str] = []
    for character in folded:
        category = unicodedata.category(character)
        if category[0] in {"L", "M", "N"}:
            normalized.append(character)
        elif character.isspace() or category[0] in {"P", "S", "Z"}:
            normalized.append(" ")
    return " ".join("".join(normalized).split())


def edit_distance(reference: list[str], hypothesis: list[str]) -> int:
    if len(reference) < len(hypothesis):
        reference, hypothesis = hypothesis, reference
    previous = list(range(len(hypothesis) + 1))
    for reference_index, reference_unit in enumerate(reference, start=1):
        current = [reference_index]
        for hypothesis_index, hypothesis_unit in enumerate(hypothesis, start=1):
            current.append(
                min(
                    previous[hypothesis_index] + 1,
                    current[hypothesis_index - 1] + 1,
                    previous[hypothesis_index - 1] + (reference_unit != hypothesis_unit),
                )
            )
        previous = current
    return previous[-1]


def error_counts(reference: str, hypothesis: str, *, words: bool) -> ErrorCounts:
    normalized_reference = normalize(reference)
    normalized_hypothesis = normalize(hypothesis)
    if words:
        reference_units = normalized_reference.split()
        hypothesis_units = normalized_hypothesis.split()
    else:
        reference_units = [unit for unit in normalized_reference if not unit.isspace()]
        hypothesis_units = [unit for unit in normalized_hypothesis if not unit.isspace()]
    return ErrorCounts(
        edit_distance(reference_units, hypothesis_units),
        len(reference_units),
    )


def score_records(records: Iterable[dict[str, object]]) -> tuple[ErrorCounts, ErrorCounts, int]:
    word_errors = 0
    reference_words = 0
    character_errors = 0
    reference_characters = 0
    count = 0
    for line_number, record in enumerate(records, start=1):
        if not isinstance(record, dict):
            raise ValueError(f"Record {line_number} must be a JSON object.")
        reference = record.get("reference")
        hypothesis = record.get("hypothesis")
        if not isinstance(reference, str) or not isinstance(hypothesis, str):
            raise ValueError(
                f"Record {line_number} must contain string reference and hypothesis fields."
            )
        words = error_counts(reference, hypothesis, words=True)
        characters = error_counts(reference, hypothesis, words=False)
        word_errors += words.errors
        reference_words += words.reference_units
        character_errors += characters.errors
        reference_characters += characters.reference_units
        count += 1
    return (
        ErrorCounts(word_errors, reference_words),
        ErrorCounts(character_errors, reference_characters),
        count,
    )


def read_jsonl(path: Path) -> list[dict[str, object]]:
    records: list[dict[str, object]] = []
    with path.open(encoding="utf-8") as source:
        for line_number, line in enumerate(source, start=1):
            if not line.strip():
                continue
            try:
                value = json.loads(line)
            except json.JSONDecodeError as exception:
                raise ValueError(f"Invalid JSON on line {line_number}: {exception.msg}") from exception
            if not isinstance(value, dict):
                raise ValueError(f"Line {line_number} must contain a JSON object.")
            records.append(value)
    if not records:
        raise ValueError("The results file contains no transcript records.")
    return records


def format_rate(counts: ErrorCounts) -> str:
    if counts.rate is None:
        return "undefined (no reference units)"
    return f"{counts.rate:.2%} ({counts.errors}/{counts.reference_units})"


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Compute aggregate word and character error rates from transcript JSONL."
    )
    parser.add_argument("results", type=Path, help="JSON Lines with reference and hypothesis strings")
    arguments = parser.parse_args()
    try:
        wer, cer, records = score_records(read_jsonl(arguments.results))
    except (OSError, ValueError) as exception:
        print(f"score.py: {exception}", file=sys.stderr)
        return 2
    print(f"Records: {records}")
    print(f"WER: {format_rate(wer)}")
    print(f"CER: {format_rate(cer)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
