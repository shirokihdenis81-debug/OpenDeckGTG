// pdf.js only reads text here; it never draws. These stubs stop its "Cannot polyfill DOMMatrix/Path2D" warnings.
globalThis.DOMMatrix ||= class DOMMatrix {};
globalThis.Path2D ||= class Path2D {};
