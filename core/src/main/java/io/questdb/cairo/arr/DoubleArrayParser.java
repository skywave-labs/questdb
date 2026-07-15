/*+*****************************************************************************
 *     ___                  _   ____  ____
 *    / _ \ _   _  ___  ___| |_|  _ \| __ )
 *   | | | | | | |/ _ \/ __| __| | | |  _ \
 *   | |_| | |_| |  __/\__ \ |_| |_| | |_) |
 *    \__\_\\__,_|\___||___/\__|____/|____/
 *
 *  Copyright (c) 2014-2019 Appsicle
 *  Copyright (c) 2019-2026 QuestDB
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 ******************************************************************************/

package io.questdb.cairo.arr;

import io.questdb.cairo.ColumnType;
import io.questdb.cairo.vm.api.MemoryA;
import io.questdb.std.DoubleList;
import io.questdb.std.IntList;
import io.questdb.std.Numbers;
import io.questdb.std.NumericException;

public final class DoubleArrayParser extends MutableArray implements FlatArrayView {
    private static final int ELEMENT_KIND_ARRAY = 2;
    private static final int ELEMENT_KIND_SCALAR = 1;
    private static final int ELEMENT_KIND_UNKNOWN = 0;

    private final IntList elementKinds = new IntList();
    private final DoubleList values = new DoubleList();
    private boolean allowNullElements;

    public DoubleArrayParser() {
        this.flatView = this;
    }

    @Override
    public void appendToMemFlat(MemoryA mem, int offset, int length) {
        for (int i = 0, n = Math.min(values.size(), length); i < n; i++) {
            mem.putDouble(values.getQuick(i + offset));
        }
    }

    @Override
    public double getDoubleAtAbsIndex(int elemIndex) {
        return values.getQuick(elemIndex);
    }

    @Override
    public long getLongAtAbsIndex(int elemIndex) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int length() {
        return values.size();
    }

    public void of(CharSequence input) {
        of(input, -1);
    }

    public void of(CharSequence input, int expectedDimCount) {
        of(input, expectedDimCount, false);
    }

    public void of(CharSequence input, int expectedDimCount, boolean allowNullElements) {
        values.clear();
        shape.clear();
        strides.clear();
        elementKinds.clear();
        flatViewLength = 0;
        flatViewOffset = 0;
        type = ColumnType.UNDEFINED;
        this.allowNullElements = allowNullElements;
        if (expectedDimCount != -1 && (expectedDimCount < 1 || expectedDimCount > ColumnType.ARRAY_NDIMS_LIMIT)) {
            throw new IllegalArgumentException("expected dimension count out of range [expected=" + expectedDimCount + ']');
        }
        if (input == null) {
            type = ColumnType.NULL;
            return;
        }
        parse(input);
        if (expectedDimCount != -1) {
            if (shape.size() < expectedDimCount) {
                if (isEmpty()) {
                    // empty arrays can show fewer dimensions when serialized into string,
                    // we can cast them to expected dimensions
                    shape.extendAndSet(expectedDimCount - 1, 0);
                } else {
                    // non-empty arrays must have the same number of dimensions as expected
                    throw new IllegalArgumentException("expected " + expectedDimCount + " dimensions, got " + shape.size());
                }
            } else if (shape.size() > expectedDimCount) {
                // Arrays with more dimensions than expected are not allowed, even if they are empty.
                // Think of `{{},{}}' - this is an empty array, but we cannot insert it into a 1-dimensional array
                // since it most likely means an error in the input
                throw new IllegalArgumentException("expected " + expectedDimCount + " dimensions, got " + shape.size());
            }
        }

        long cardinality = 1;
        for (int i = 0, n = shape.size(); i < n; i++) {
            cardinality *= shape.getQuick(i);
        }
        if (cardinality != values.size()) {
            throw new IllegalArgumentException("array shape does not match element count [shape=" + shape +
                    ", elementCount=" + values.size() + ']');
        }

        type = ColumnType.encodeArrayType(ColumnType.DOUBLE, shape.size());
        resetToDefaultStrides();
    }

    private void parse(CharSequence input) {
        assert strides.size() == 0;

        final int inputLength = input.length();
        int position = skipWhitespace(input, 0);
        if (position == inputLength) {
            throw invalidArray(position, "array expected");
        }

        final char open = input.charAt(position);
        final char close;
        if (open == '[') {
            close = ']';
        } else if (open == '{') {
            close = '}';
        } else {
            throw invalidArray(position, "array must start with '[' or '{'");
        }

        position = parseArray(input, position, 0, open, close);
        position = skipWhitespace(input, position);
        if (position != inputLength) {
            throw invalidArray(position, "unexpected trailing content");
        }
    }

    private static IllegalArgumentException invalidArray(int position, String message) {
        return new IllegalArgumentException(message + " [position=" + position + ']');
    }

    private static boolean isArrayDelimiter(char c) {
        return c == '[' || c == ']' || c == '{' || c == '}';
    }

    private static boolean isNull(CharSequence input, int lo, int hi) {
        return hi - lo == 4
                && (input.charAt(lo) | 32) == 'n'
                && (input.charAt(lo + 1) | 32) == 'u'
                && (input.charAt(lo + 2) | 32) == 'l'
                && (input.charAt(lo + 3) | 32) == 'l';
    }

    private static boolean isWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static int skipWhitespace(CharSequence input, int position) {
        final int n = input.length();
        while (position < n && isWhitespace(input.charAt(position))) {
            position++;
        }
        return position;
    }

    private void parseAndAddNumber(CharSequence input, int lo, int hi, boolean quoted) {
        while (lo < hi && isWhitespace(input.charAt(lo))) {
            lo++;
        }
        while (hi > lo && isWhitespace(input.charAt(hi - 1))) {
            hi--;
        }
        if (lo == hi) {
            throw invalidArray(lo, "number expected");
        }

        if (!quoted && isNull(input, lo, hi)) {
            if (!allowNullElements) {
                throw invalidArray(lo, "NULL is not supported in arrays");
            }
            values.add(Double.NaN);
        } else {
            try {
                values.add(Numbers.parseDouble(input, lo, hi - lo));
            } catch (NumericException e) {
                throw new IllegalArgumentException("invalid number format [position=" + lo + ']', e);
            }
        }
    }

    private int parseArray(CharSequence input, int position, int depth, char open, char close) {
        if (depth >= ColumnType.ARRAY_NDIMS_LIMIT) {
            throw invalidArray(position, "array has too many dimensions");
        }
        if (input.charAt(position) != open) {
            throw invalidArray(position, "mixed array delimiters");
        }

        final int inputLength = input.length();
        int currentCount = 0;
        position = skipWhitespace(input, position + 1);
        if (position >= inputLength) {
            throw invalidArray(position, "unterminated array");
        }
        if (input.charAt(position) == close) {
            updateShapeInfo(depth, 0, position);
            return position + 1;
        }

        while (true) {
            if (position >= inputLength) {
                throw invalidArray(position, "unterminated array");
            }

            final char c = input.charAt(position);
            if (c == open) {
                updateElementKind(depth, ELEMENT_KIND_ARRAY, position);
                position = parseArray(input, position, depth + 1, open, close);
            } else if (c == '[' || c == '{') {
                throw invalidArray(position, "mixed array delimiters");
            } else if (c == ',' || c == close) {
                throw invalidArray(position, "array element expected");
            } else if (c == ']' || c == '}') {
                throw invalidArray(position, "mismatched array delimiter");
            } else {
                updateElementKind(depth, ELEMENT_KIND_SCALAR, position);
                position = parseNumber(input, position);
            }
            currentCount++;

            position = skipWhitespace(input, position);
            if (position >= inputLength) {
                throw invalidArray(position, "unterminated array");
            }

            final char separator = input.charAt(position);
            if (separator == ',') {
                position = skipWhitespace(input, position + 1);
                if (position >= inputLength) {
                    throw invalidArray(position, "array element expected");
                }
                final char next = input.charAt(position);
                if (next == ',' || next == close) {
                    throw invalidArray(position, "array element expected");
                }
                continue;
            }
            if (separator == close) {
                updateShapeInfo(depth, currentCount, position);
                return position + 1;
            }
            if (isArrayDelimiter(separator)) {
                throw invalidArray(position, "mismatched or mixed array delimiter");
            }
            throw invalidArray(position, "expected ',' or '" + close + "'");
        }
    }

    private int parseNumber(CharSequence input, int position) {
        final int inputLength = input.length();
        if (input.charAt(position) == '"') {
            final int numberStart = ++position;
            while (position < inputLength && input.charAt(position) != '"') {
                position++;
            }
            if (position == inputLength) {
                throw invalidArray(position, "unterminated quoted number");
            }
            parseAndAddNumber(input, numberStart, position, true);
            return position + 1;
        }

        final int numberStart = position;
        while (position < inputLength) {
            final char c = input.charAt(position);
            if (c == ',' || isArrayDelimiter(c)) {
                break;
            }
            position++;
        }
        parseAndAddNumber(input, numberStart, position, false);
        return position;
    }

    private void updateElementKind(int depth, int kind, int position) {
        while (elementKinds.size() <= depth) {
            elementKinds.add(ELEMENT_KIND_UNKNOWN);
        }
        final int observedKind = elementKinds.getQuick(depth);
        if (observedKind == ELEMENT_KIND_UNKNOWN) {
            elementKinds.setQuick(depth, kind);
        } else if (observedKind != kind) {
            throw invalidArray(position, "cannot mix scalar and sub-array elements at the same depth");
        }
    }

    private void updateShapeInfo(int depth, int currentCount, int position) {
        while (shape.size() <= depth) {
            shape.add(-1);
        }
        final int alreadyObservedCount = shape.getQuick(depth);
        if (alreadyObservedCount == -1) {
            shape.setQuick(depth, currentCount);
        } else if (currentCount != alreadyObservedCount) {
            throw new IllegalArgumentException("element counts in sub-arrays don't match [depth=" + depth +
                    ", currentCount=" + currentCount +
                    ", alreadyObservedCount=" + alreadyObservedCount +
                    ", position=" + position + "]");
        }
    }
}
