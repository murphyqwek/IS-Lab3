#!/usr/bin/env python3
"""Generate valid import JSONs of requested exact byte size, based on a template.

Example:
    python3 generate_imports.py --template 'valid-import(2).json' --out imports 100KB 1MB 10MB

The generated files preserve the template's fields and nulls. Events, venues,
and locations receive unique names. Tickets stay empty (as in the template).
"""

import argparse
import json
import re
import uuid
from copy import deepcopy
from decimal import Decimal
from pathlib import Path

SECTIONS = ("coordinates", "events", "persons", "venues", "locations", "tickets")
WEIGHTS = {"coordinates": 12, "events": 32, "persons": 12, "venues": 30, "locations": 14}
UNITS = {
    "B": 1, "KB": 1000, "MB": 1000**2, "GB": 1000**3,
    "KIB": 1024, "MIB": 1024**2, "GIB": 1024**3,
}


def parse_size(value: str) -> int:
    match = re.fullmatch(r"(\d+(?:\.\d+)?)(B|KB|MB|GB|KIB|MIB|GIB)", value.upper())
    if not match:
        raise argparse.ArgumentTypeError(f"Некорректный размер: {value} (пример: 100KB, 1MB, 10MiB)")
    size = int(Decimal(match.group(1)) * UNITS[match.group(2)])
    if size < 1024:
        raise argparse.ArgumentTypeError("Минимальный размер — 1KB (1024 байта)")
    return size


def encode(value) -> bytes:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def make_record(template: dict, section: str, i: int, prefix: str) -> dict:
    source = template[section]
    record = deepcopy(source[i % len(source)])
    if section == "events":
        record["name"] = f"Event-{prefix}-{i:09d}"
    elif section == "venues":
        record["name"] = f"Venue-{prefix}-{i:09d}"
    elif section == "locations":
        record["name"] = f"Location-{prefix}-{i:09d}"
    return record


def generate(template: dict, path: Path, target: int, prefix: str) -> dict:
    empty_document = {section: [] for section in SECTIONS}
    overhead = len(encode(empty_document))
    if target <= overhead:
        raise ValueError("Размер меньше минимального размера JSON-документа")
    available = target - overhead
    counts = {}

    with path.open("wb") as output:
        output.write(b"{")
        for section_index, section in enumerate(SECTIONS):
            if section_index:
                output.write(b",")
            output.write(encode(section))
            output.write(b":[")

            count = 0
            used = 0
            budget = available * WEIGHTS.get(section, 0) // 100
            if section != "tickets":  # В образце tickets = []
                while True:
                    payload = encode(make_record(template, section, count, prefix))
                    cost = len(payload) + (1 if count else 0)  # запятая перед следующим элементом
                    if used + cost > budget:
                        break
                    if count:
                        output.write(b",")
                    output.write(payload)
                    used += cost
                    count += 1
            counts[section] = count
            output.write(b"]")
        output.write(b"}")
        difference = target - output.tell()
        if difference < 0:
            raise RuntimeError("Получившийся JSON превысил целевой размер")
        output.write(b" " * difference)  # Допустимые пробелы после JSON, точный размер файла
    return counts


def main() -> None:
    parser = argparse.ArgumentParser(description="Генерация JSON-файлов импорта заданного размера")
    parser.add_argument("sizes", nargs="+", help="Например: 100KB 1MB 10MB 100MiB")
    parser.add_argument("--template", type=Path, default=Path("valid-import(2).json"))
    parser.add_argument("--out", type=Path, default=Path("generated_imports"))
    parser.add_argument("--prefix", default=None, help="Необязательный префикс имён (по умолчанию случайный)")
    args = parser.parse_args()

    with args.template.open("r", encoding="utf-8") as source:
        template = json.load(source)
    for section in SECTIONS[:-1]:
        if not isinstance(template.get(section), list) or not template[section]:
            parser.error(f"В шаблоне секция '{section}' должна содержать хотя бы один объект")
    if template.get("tickets") != []:
        parser.error("Скрипт рассчитан на шаблон с tickets: []")

    args.out.mkdir(parents=True, exist_ok=True)
    run_id = args.prefix if args.prefix is not None else uuid.uuid4().hex[:10]
    for index, size_text in enumerate(args.sizes, 1):
        try:
            byte_count = parse_size(size_text)
        except argparse.ArgumentTypeError as exc:
            parser.error(str(exc))
        path = args.out / f"import_{size_text.lower()}_{run_id}_{index}.json"
        counts = generate(template, path, byte_count, f"{run_id}-{index}")
        print(f"{path} — {path.stat().st_size:,} байт; "
              + ", ".join(f"{name}: {counts[name]}" for name in SECTIONS))


if __name__ == "__main__":
    main()
