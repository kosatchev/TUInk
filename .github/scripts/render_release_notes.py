#!/usr/bin/env python3
"""Resolve release-note Markdown links against the exact published source ref."""
import argparse
from pathlib import Path
import re
from urllib.parse import quote, unquote, urlsplit


def github_url(destination, source, root, repo, ref):
    uri = urlsplit(destination)
    if uri.scheme or uri.netloc or not uri.path:
        return destination
    target = (source.parent / unquote(uri.path)).resolve()
    try:
        relative = target.relative_to(root.resolve()).as_posix()
    except ValueError as error:
        raise ValueError(f"Release-note link escapes the repository: {destination}") from error
    if not target.exists() or relative.startswith('.git/'):
        raise ValueError(f"Missing release-note target: {destination}")
    image = target.suffix.lower() in {'.png', '.gif', '.jpg', '.jpeg', '.svg', '.webp'}
    if image:
        prefix = f"https://raw.githubusercontent.com/{repo}/{ref}/"
    else:
        kind = 'tree' if target.is_dir() else 'blob'
        prefix = f"https://github.com/{repo}/{kind}/{ref}/"
    return prefix + quote(relative, safe='/@:+-._~') + (('?' + uri.query) if uri.query else '') + (('#' + uri.fragment) if uri.fragment else '')


def escaped(text, position):
    count = 0
    while position > 0 and text[position - 1] == '\\':
        position -= 1
        count += 1
    return count % 2 == 1


def destination_span(text, start):
    while start < len(text) and text[start] in ' \t':
        start += 1
    if start == len(text):
        return None
    if text[start] == '<':
        end = text.find('>', start + 1)
        return (start + 1, end) if end >= 0 else None
    end, depth = start, 0
    while end < len(text):
        char = text[end]
        if not escaped(text, end):
            if char == '(':
                depth += 1
            elif char == ')':
                if not depth:
                    break
                depth -= 1
            elif char.isspace() and not depth:
                break
        end += 1
    return (start, end) if end > start else None


def render(text, *, source, root, repo, ref):
    if not re.fullmatch(r'[\w.-]+/[\w.-]+', repo, re.ASCII):
        raise ValueError('Expected GitHub owner/repository')
    if not re.fullmatch(r'(?:[0-9a-f]{40}|v\d+\.\d+\.\d+)', ref):
        raise ValueError('Expected a full commit OID or release tag')
    fence = None
    result = []
    for line in text.splitlines(keepends=True):
        marker = re.match(r' {0,3}(`{3,}|~{3,})', line)
        if marker:
            token = marker.group(1)
            if fence is None:
                fence = token
            elif token[0] == fence[0] and len(token) >= len(fence):
                fence = None
            result.append(line)
            continue
        if fence or line.startswith(('    ', '\t')):
            result.append(line)
            continue
        if re.search(r'<(?:a|img)\b[^>]*\b(?:href|src)\s*=', line, re.I):
            raise ValueError('Use Markdown links and images in release notes instead of HTML resource tags')
        replacements = []
        definition = re.match(r' {0,3}\[[^\]\n]+\]:[ \t]*', line)
        if definition:
            span = destination_span(line, definition.end())
            if span:
                replacements.append(span)
        else:
            cursor = 0
            while cursor < len(line):
                if line[cursor] == '`' and not escaped(line, cursor):
                    length = len(line[cursor:]) - len(line[cursor:].lstrip('`'))
                    close = line.find('`' * length, cursor + length)
                    cursor = len(line) if close < 0 else close + length
                    continue
                if line.startswith('](', cursor) and not escaped(line, cursor):
                    span = destination_span(line, cursor + 2)
                    if span:
                        replacements.append(span)
                        cursor = span[1]
                        continue
                cursor += 1
        rendered, cursor = [], 0
        for start, end in replacements:
            destination = re.sub(r'\\([\\`*{}\[\]()#+.!_>~ -])', r'\1', line[start:end])
            rendered += [line[cursor:start], github_url(destination, source, root, repo, ref)]
            cursor = end
        result.append(''.join(rendered) + line[cursor:])
    return ''.join(result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', required=True)
    parser.add_argument('--ref', required=True)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[2])
    args = parser.parse_args()
    source = args.source.resolve()
    source.relative_to(args.root.resolve())
    content = render(source.read_text(encoding='utf-8'), source=source, root=args.root, repo=args.repo, ref=args.ref)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(content, encoding='utf-8')


if __name__ == '__main__':
    main()
