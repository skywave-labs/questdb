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

package io.questdb.cutlass.text.types;

import io.questdb.cairo.ColumnType;
import io.questdb.cairo.ImplicitCastException;
import io.questdb.cairo.TableWriter;
import io.questdb.cairo.arr.DoubleArrayParser;
import io.questdb.cutlass.text.Utf8Exception;
import io.questdb.griffin.SqlKeywords;
import io.questdb.std.Decimal256;
import io.questdb.std.str.DirectUtf16Sink;
import io.questdb.std.str.DirectUtf8Sequence;
import io.questdb.std.str.DirectUtf8Sink;
import io.questdb.std.str.Utf8s;

public class DoubleArrayAdapter extends AbstractTypeAdapter {
    private final DoubleArrayParser arrayParser = new DoubleArrayParser();
    private final int columnType;
    private final int dimensions;
    private final DirectUtf16Sink utf16Sink;

    public DoubleArrayAdapter(DirectUtf16Sink utf16Sink, int columnType) {
        assert ColumnType.isArray(columnType);
        assert ColumnType.decodeArrayElementType(columnType) == ColumnType.DOUBLE;
        this.utf16Sink = utf16Sink;
        this.columnType = columnType;
        this.dimensions = ColumnType.decodeArrayDimensionality(columnType);
    }

    @Override
    public int getType() {
        return columnType;
    }

    @Override
    public boolean probe(DirectUtf8Sequence text) {
        if (!hasArrayDelimiters(text)) {
            return false;
        }

        utf16Sink.clear();
        if (!Utf8s.utf8ToUtf16EscConsecutiveQuotes(text.lo(), text.hi(), utf16Sink)) {
            return false;
        }

        try {
            arrayParser.of(utf16Sink, dimensions, true);
            return true;
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            return false;
        }
    }

    @Override
    public void write(TableWriter.Row row, int column, DirectUtf8Sequence value) throws Exception {
        write(row, column, value, utf16Sink, null, null, arrayParser);
    }

    @Override
    public void write(
            TableWriter.Row row,
            int column,
            DirectUtf8Sequence value,
            DirectUtf16Sink utf16Sink,
            DirectUtf8Sink utf8Sink,
            Decimal256 decimal256
    ) throws Exception {
        write(row, column, value, utf16Sink, utf8Sink, decimal256, arrayParser);
    }

    @Override
    public void write(
            TableWriter.Row row,
            int column,
            DirectUtf8Sequence value,
            DirectUtf16Sink utf16Sink,
            DirectUtf8Sink utf8Sink,
            Decimal256 decimal256,
            DoubleArrayParser arrayParser
    ) throws Exception {
        if (value.size() == 0 || SqlKeywords.isNullKeyword(value)) {
            arrayParser.of(null);
        } else {
            utf16Sink.clear();
            if (!Utf8s.utf8ToUtf16EscConsecutiveQuotes(value.lo(), value.hi(), utf16Sink)) {
                throw Utf8Exception.INSTANCE;
            }
            try {
                arrayParser.of(utf16Sink, dimensions, true);
            } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
                throw ImplicitCastException.inconvertibleValue(value, ColumnType.VARCHAR, columnType);
            }
        }
        row.putArray(column, arrayParser);
    }

    private static boolean hasArrayDelimiters(DirectUtf8Sequence text) {
        int lo = 0;
        int hi = text.size() - 1;
        while (lo <= hi && isAsciiWhitespace(text.byteAt(lo))) {
            lo++;
        }
        while (hi >= lo && isAsciiWhitespace(text.byteAt(hi))) {
            hi--;
        }
        if (lo >= hi) {
            return false;
        }
        final byte open = text.byteAt(lo);
        final byte close = text.byteAt(hi);
        return (open == '[' && close == ']') || (open == '{' && close == '}');
    }

    private static boolean isAsciiWhitespace(byte b) {
        return b == ' ' || b == '\t' || b == '\n' || b == '\r';
    }
}
