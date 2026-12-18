/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.typescript.compiler.api;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A source file as the compiler API encodes it: a header, a string table and a flat array of 28-byte node records
 * in source order. The format is described in {@code tsc/internal/api/encoder/encoder.go} of the compiler.
 *
 * <p>A node is addressed by its index in the array. Index 0 is the nil node, index 1 the source file itself. A
 * node's first child is the record after it, and the children are linked through their next-sibling index. A list of
 * nodes is itself a node, of the kind {@link #NODE_LIST}, whose children are the elements.</p>
 */
@Experimental
@Internal
public final class TscSourceFile {

    /**
     * The version of the binary format this class reads: 10 from TypeScript 7.1.2 on, which adds the node
     * of the {@code commonJsModuleIndicator} of a source file after the fields read here.
     */
    public static final int PROTOCOL_VERSION = 10;

    /**
     * The kind of the node that stands for a list of nodes.
     */
    public static final int NODE_LIST = 0xFFFFFFFF;

    private static final int HEADER_METADATA = 0;
    private static final int HEADER_STRING_OFFSETS = 24;
    private static final int HEADER_STRING_DATA = 28;
    private static final int HEADER_EXTENDED_DATA = 32;
    private static final int HEADER_NODES = 40;
    private static final int HEADER_SOURCE_FILE_ID = 44;
    private static final int HEADER_SIZE = 64;

    private static final int NODE_SIZE = 28;
    private static final int NODE_KIND = 0;
    private static final int NODE_POS = 4;
    private static final int NODE_END = 8;
    private static final int NODE_NEXT = 12;
    private static final int NODE_PARENT = 16;
    private static final int NODE_DATA = 20;
    private static final String[] PREFIX_OPERATORS = {"PlusToken", "MinusToken", "TildeToken", "ExclamationToken", "PlusPlusToken", "MinusMinusToken"};
    private static final String[] POSTFIX_OPERATORS = {"PlusPlusToken", "MinusMinusToken"};
    private static final int NODE_FLAGS = 24;

    private static final int DATA_TYPE_MASK = 0xC0000000;
    private static final int DATA_TYPE_STRING = 0x40000000;
    private static final int DATA_TYPE_EXTENDED = 0x80000000;
    private static final int DATA_INDEX_MASK = 0x00FFFFFF;
    private static final int DATA_CHILD_MASK = 0x000000FF;

    private static final int SOURCE_FILE_TEXT = 0;
    private static final int SOURCE_FILE_NAME = 4;
    private static final int SOURCE_FILE_PATH = 8;

    private final ByteBuffer data;
    private final TscSyntax syntax;
    private final int stringOffsets;
    private final int stringData;
    private final int extendedData;
    private final int nodes;
    private final int nodeCount;
    private final String fileName;
    private final String path;
    private final long id;
    private final int textIndex;
    private @Nullable String text;

    /**
     * @param encoded The response of a {@code getSourceFile} request
     * @param syntax The syntax tables of the compiler that encoded it
     */
    public TscSourceFile(byte[] encoded, TscSyntax syntax) {
        if (encoded.length < HEADER_SIZE + 2 * NODE_SIZE) {
            throw new IllegalArgumentException("Not an encoded source file: " + encoded.length + " bytes");
        }
        this.data = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN);
        this.syntax = syntax;
        int version = data.getInt(HEADER_METADATA) >>> 24;
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("The source file uses version " + version + " of the binary format, this client reads version " + PROTOCOL_VERSION);
        }
        this.stringOffsets = data.getInt(HEADER_STRING_OFFSETS);
        this.stringData = data.getInt(HEADER_STRING_DATA);
        this.nodes = data.getInt(HEADER_NODES);
        // what identifies the file to the compiler in the handles of its nodes, for as long as the snapshot is open
        this.id = data.getLong(HEADER_SOURCE_FILE_ID);
        this.nodeCount = (encoded.length - nodes) / NODE_SIZE;
        int root = data(root());
        if ((root & DATA_TYPE_MASK) != DATA_TYPE_EXTENDED) {
            throw new IllegalArgumentException("The root node is not a source file");
        }
        this.extendedData = data.getInt(HEADER_EXTENDED_DATA);
        int extended = extendedData + (root & DATA_INDEX_MASK);
        this.textIndex = data.getInt(extended + SOURCE_FILE_TEXT);
        this.fileName = string(data.getInt(extended + SOURCE_FILE_NAME));
        this.path = string(data.getInt(extended + SOURCE_FILE_PATH));
    }

    /**
     * @return The index of the source file node
     */
    public int root() {
        return 1;
    }

    /**
     * @return The number of node records, the nil node included
     */
    public int nodeCount() {
        return nodeCount;
    }

    /**
     * @return The file name as the compiler resolved it
     */
    public String fileName() {
        return fileName;
    }

    /**
     * @return The canonical path that identifies the file in node handles
     */
    public String path() {
        return path;
    }

    /**
     * @param node A node index
     * @return The number of its syntax kind, or {@link #NODE_LIST}
     */
    public int kind(int node) {
        return data.getInt(offset(node) + NODE_KIND);
    }

    /**
     * @param node A node index
     * @return The name of its syntax kind, {@code NodeList} for a list
     */
    public String kindName(int node) {
        int kind = kind(node);
        if (kind == NODE_LIST) {
            return "NodeList";
        }
        String name = syntax.name(kind);
        return name != null ? name : "Kind" + kind;
    }

    /**
     * @param node A node index
     * @param kindName The name of a syntax kind
     * @return Whether the node is of that kind
     */
    public boolean is(int node, String kindName) {
        return node != 0 && kind(node) == syntax.kind(kindName);
    }

    /**
     * @param node A node index
     * @return The offset of the node in the source text in UTF-16 code units, leading trivia included
     */
    public int pos(int node) {
        return data.getInt(offset(node) + NODE_POS);
    }

    /**
     * @param node A node index
     * @return The offset the node ends at in the source text in UTF-16 code units
     */
    public int end(int node) {
        return data.getInt(offset(node) + NODE_END);
    }

    /**
     * @param node A node index
     * @return The index of its parent, 0 for the source file. An element of a list has the list as its parent.
     */
    public int parent(int node) {
        return data.getInt(offset(node) + NODE_PARENT);
    }

    /**
     * @param node A node index
     * @return The node flags
     */
    public int flags(int node) {
        return data.getInt(offset(node) + NODE_FLAGS);
    }

    /**
     * @param node A node index
     * @return The six bits a few kinds keep beside their data: whether a heritage clause is an implements clause in
     *     bit 0, the position of the operator of a unary expression among the operators of its kind in all six
     */
    public int bits(int node) {
        return data(node) >>> 24 & 0x3F;
    }

    /**
     * @param node The index of a prefix or postfix unary expression
     * @return The name of the syntax kind of its operator, for example {@code PlusPlusToken}
     */
    public @Nullable String operatorName(int node) {
        // the compiler numbers the operators of each kind from 0, and does not encode their syntax kind
        String[] operators = is(node, "PostfixUnaryExpression") ? POSTFIX_OPERATORS : PREFIX_OPERATORS;
        int operator = bits(node);
        return operator < operators.length ? operators[operator] : null;
    }

    /**
     * @param node A node index
     * @return The index of its first child, 0 if it has none
     */
    public int firstChild(int node) {
        int candidate = node + 1;
        return candidate < nodeCount && parent(candidate) == node ? candidate : 0;
    }

    /**
     * @param node A node index
     * @return The index of its next sibling, 0 if it is the last child
     */
    public int nextSibling(int node) {
        return data.getInt(offset(node) + NODE_NEXT);
    }

    /**
     * @param node A node index
     * @return The indexes of its children, or of its elements if the node is a list
     */
    public List<Integer> children(int node) {
        List<Integer> children = new ArrayList<>();
        for (int child = firstChild(node); child != 0; child = nextSibling(child)) {
            children.add(child);
        }
        return children;
    }

    /**
     * Finds a child by the name of the property it is assigned to, for example the {@code name} of a class
     * declaration. A property that holds several nodes resolves to the list node.
     *
     * @param node A node index
     * @param property The property name
     * @return The index of the child, 0 if the property is absent
     */
    public int child(int node, String property) {
        String[] properties = syntax.childProperties(kind(node));
        int value = data(node);
        int child = firstChild(node);
        if ((value & DATA_TYPE_MASK) != 0) {
            // The source file keeps extended data where other kinds keep the mask, and always has all its children
            for (int i = 0; i < properties.length && child != 0; i++, child = nextSibling(child)) {
                if (properties[i].equals(property)) {
                    return child;
                }
            }
            return 0;
        }
        int mask = value & DATA_CHILD_MASK;
        if (mask == 0) {
            // A kind with a single child property needs no mask to tell which property the child is
            return properties.length == 1 && properties[0].equals(property) ? child : 0;
        }
        for (int i = 0; i < properties.length && child != 0; i++) {
            if ((mask & 1 << i) != 0) {
                if (properties[i].equals(property)) {
                    return child;
                }
                child = nextSibling(child);
            } else if (properties[i].equals(property)) {
                return 0;
            }
        }
        return 0;
    }

    /**
     * @param node A node index
     * @param property The name of a property that holds a list
     * @return The indexes of the elements, empty if the property is absent
     */
    public List<Integer> list(int node, String property) {
        int list = child(node, property);
        return list == 0 ? List.of() : children(list);
    }

    /**
     * @param node The index of an identifier, a literal or another node with a text property
     * @return The text, or null if the node has none
     */
    public @Nullable String text(int node) {
        int value = data(node);
        if (kind(node) == NODE_LIST) {
            return null;
        }
        return switch (value & DATA_TYPE_MASK) {
            case DATA_TYPE_STRING -> string(value & DATA_INDEX_MASK);
            // Literals keep their text first in their extended data, ahead of the literal flags
            case DATA_TYPE_EXTENDED -> string(data.getInt(extendedData + (value & DATA_INDEX_MASK)));
            default -> null;
        };
    }

    /**
     * @param node A node index
     * @return The source text the node spans, leading trivia included
     */
    public String sourceText(int node) {
        return text().substring(pos(node), end(node));
    }

    /**
     * @return The text of the file. Node positions are offsets into it, which a Java string shares with the compiler
     *     because both count UTF-16 code units.
     */
    public String text() {
        String decoded = text;
        if (decoded == null) {
            decoded = string(textIndex);
            text = decoded;
        }
        return decoded;
    }

    /**
     * @param node A node index
     * @return The handle that identifies the node in API requests: its index and the identifier of its file, as in
     *     {@code 12.#345}
     */
    public String handle(int node) {
        if (id == 0) {
            throw new IllegalStateException("The compiler gave " + fileName + " no identifier, which the handles of its nodes need");
        }
        offset(node);
        return node + ".#" + id;
    }

    /**
     * @param handle A handle of a node in an API response, which names its index, its kind, the identifier of its
     *     file and the path of its file, as in {@code 12.80.#345./project/src/app.ts}
     * @return The handle of the node in API requests, as in {@code 12.#345}, or null where it is written otherwise
     */
    public static @Nullable String requestHandle(String handle) {
        int kind = handle.indexOf('.');
        int file = kind < 0 ? -1 : handle.indexOf('.', kind + 1);
        int path = file < 0 ? -1 : handle.indexOf('.', file + 1);
        if (path < 0 || handle.charAt(file + 1) != '#') {
            return null;
        }
        return handle.substring(0, kind) + handle.substring(file, path);
    }

    /**
     * @param handle A handle of a node in an API response, as in {@code 12.80.#345./project/src/app.ts}
     * @return The path of the file of the node, as in {@code /project/src/app.ts}, or null where it is written
     *     otherwise
     */
    public static @Nullable String handlePath(String handle) {
        int kind = handle.indexOf('.');
        int file = kind < 0 ? -1 : handle.indexOf('.', kind + 1);
        int path = file < 0 ? -1 : handle.indexOf('.', file + 1);
        return path < 0 || handle.charAt(file + 1) != '#' ? null : handle.substring(path + 1);
    }

    private int data(int node) {
        return data.getInt(offset(node) + NODE_DATA);
    }

    private int offset(int node) {
        if (node < 0 || node >= nodeCount) {
            throw new IndexOutOfBoundsException("Node " + node + " of " + nodeCount);
        }
        return nodes + node * NODE_SIZE;
    }

    private String string(int index) {
        int start = data.getInt(stringOffsets + index * Integer.BYTES);
        int end = data.getInt(stringOffsets + (index + 1) * Integer.BYTES);
        return new String(data.array(), stringData + start, end - start, StandardCharsets.UTF_8);
    }
}
