#!/usr/bin/env python3
"""Render Debian documentation dates from the reproducible source epoch."""
import argparse
from datetime import datetime, timezone
from email.utils import format_datetime
from pathlib import Path

MONTHS = 'January February March April May June July August September October November December'.split()


def replacements(version, epoch):
    if epoch < 0:
        raise ValueError('SOURCE_DATE_EPOCH must be nonnegative')
    date = datetime.fromtimestamp(epoch, timezone.utc)
    return {'@VERSION@': version, '@RELEASE_DATE@': format_datetime(date),
            '@MAN_MONTH@': f'{MONTHS[date.month - 1]} {date.year}'}


def render(version, epoch, template):
    for key, value in replacements(version, epoch).items():
        template = template.replace(key, value)
    return template


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', required=True)
    parser.add_argument('--epoch', type=int, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    for filename in ['changelog', 'tuink.1']:
        template = Path(__file__).with_name(filename + '.template').read_text(encoding='utf-8')
        (args.output / filename).write_text(render(args.version, args.epoch, template), encoding='utf-8')


if __name__ == '__main__':
    main()
