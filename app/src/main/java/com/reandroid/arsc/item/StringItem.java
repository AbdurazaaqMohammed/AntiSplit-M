/*
 *  Copyright (C) 2022 github.com/REAndroid
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.reandroid.arsc.item;

import com.reandroid.arsc.base.Block;
import com.reandroid.arsc.coder.ThreeByteCharsetDecoder;
import com.reandroid.arsc.coder.XmlSanitizer;
import com.reandroid.arsc.io.BlockReader;
import com.reandroid.arsc.list.StringItemList;
import com.reandroid.arsc.pool.StringPool;
import com.reandroid.json.JSONConvert;
import com.reandroid.json.JSONObject;
import com.reandroid.utils.CompareUtil;
import com.reandroid.utils.HashSetStore;
import com.reandroid.utils.ObjectsUtil;
import com.reandroid.utils.collection.ComputeIterator;
import com.reandroid.xml.StyleDocument;
import org.xmlpull.v1.XmlSerializer;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import com.reandroid.utils.function.Predicate;

public class StringItem extends StringBlock implements JSONConvert<JSONObject>, Comparable<StringItem> {

    private boolean mUtf8;
    private Object mReferencedSet;
    private StyleItem mStyleItem;

    public StringItem(boolean utf8) {
        super();
        this.mUtf8 = utf8;
    }

    public StyleDocument getStyleDocument() {
        if (hasStyle()) {
            return getStyle().build(get());
        }
        return null;
    }

    public<T extends Block> Iterator<T> getUsers(Class<T> parentClass) {
        return getUsers(parentClass, null);
    }
    public<T extends Block> Iterator<T> getUsers(Class<T> parentClass,
                                                 Predicate<T> resultFilter) {
        return ComputeIterator.of(getReferences(), referenceItem -> {
            T result = referenceItem.getReferredParent(parentClass);
            if (result == null || resultFilter != null && !resultFilter.test(result)) {
                result = null;
            }
            return result;
        });

    }

    public void removeReference(ReferenceItem reference) {
        mReferencedSet = HashSetStore.remove(mReferencedSet, reference);
    }
    public void clearReferences() {
        mReferencedSet = HashSetStore.clear(mReferencedSet);
    }
    public boolean hasReference() {
        ensureStringLinkUnlocked();
        return HashSetStore.containsIf(mReferencedSet, NON_STYLE_INDEX);
    }
    public int getReferencesSize() {
        return HashSetStore.size(mReferencedSet);
    }
    public Iterator<ReferenceItem> getReferences() {
        ensureStringLinkUnlocked();
        return HashSetStore.iterator(mReferencedSet);
    }
    void ensureStringLinkUnlocked() {
        StringPool<?> stringPool = getParentInstance(StringPool.class);
        if (stringPool != null) {
            stringPool.ensureStringLinkUnlockedInternal();
        }
    }
    public void addReference(ReferenceItem reference) {
        if (reference != null) {
            mReferencedSet = HashSetStore.add(mReferencedSet, reference);
            int index = this.getIndex();
            if (reference.get() != index) {
                reference.set(index);
            }
        }
    }
    private void reUpdateReferences(int newIndex) {
        Iterator<ReferenceItem> iterator = HashSetStore.clonedIterator(mReferencedSet);
        while (iterator.hasNext()) {
            ReferenceItem reference = iterator.next();
            reference.set(newIndex);
        }
    }
    public void onRemoved() {
        clearStyle();
        setParent(null);
    }
    @Override
    public void onIndexChanged(int oldIndex, int newIndex) {
        reUpdateReferences(newIndex);
    }
    @SuppressWarnings("unchecked")
    @Override
    protected void onStringChanged(String old, String text) {
        super.onStringChanged(old, text);
        StringItemList<StringItem> stringPool = getParentInstance(StringItemList.class);
        if (stringPool != null) {
            stringPool.onStringChanged(old, this);
        }
    }

    public void serializeText(XmlSerializer serializer) throws IOException {
        serializeText(serializer, false);
    }
    public void serializeText(XmlSerializer serializer, boolean escapeValues) throws IOException {
        String text = get();
        if (text == null) {
            return;
        }
        if (escapeValues) {
            text = XmlSanitizer.escapeDecodedValue(text);
        } else {
            text = XmlSanitizer.escapeSpecialCharacter(text);
        }
        serializer.text(text);
    }
    public void serializeAttribute(XmlSerializer serializer, String namespace, String name) throws IOException {
        String text = get();
        if (text == null) {
            text = "";
        }
        serializer.attribute(namespace, name, XmlSanitizer.escapeSpecialCharacter(text));
    }
    public String getHtml() {
        String text = get();
        if (text == null) {
            return null;
        }
        StyleItem styleItem = getStyle();
        if (styleItem == null) {
            return text;
        }
        return styleItem.applyStyle(text, false, false);
    }
    public String getXml() {
        return getXml(false);
    }
    public String getXml(boolean escapeXmlText) {
        String text = get();
        if (text == null) {
            return null;
        }
        StyleItem styleItem = getStyle();
        if (styleItem == null) {
            return text;
        }
        return styleItem.applyStyle(text, true, escapeXmlText);
    }
    @Override
    public void set(String str) {
        boolean is_null = str == null;
        setNull(is_null);
        if (is_null) {
            StyleItem style = getStyle();
            if (style != null) {
                style.clearStyle();
            }
        }
        super.set(str);
    }
    public void set(StyleDocument document) {
        String old = getXml();
        if (countBytes() == 0) {
            old = null;
        }
        clearStyle();
        this.set(document.getStyledString(), false);
        if (document.hasElements()) {
            StyleItem styleItem = getOrCreateStyle();
            styleItem.parse(document);
        }
        String update = getXml();
        onStringChanged(old, update);
    }
    public void set(JSONObject jsonObject) {
        String old = getXml();
        if (countBytes() == 0) {
            old = null;
        }
        clearStyle();
        this.set(jsonObject.getString(NAME_string), false);
        JSONObject style = jsonObject.optJSONObject(NAME_style);
        if (style != null) {
            StyleItem styleItem = getOrCreateStyle();
            styleItem.fromJson(style);
        }
        String update = getXml();
        onStringChanged(old, update);
    }

    public boolean isUtf8() {
        return mUtf8;
    }
    public void setUtf8(boolean utf8) {
        if (utf8 != mUtf8) {
            mUtf8 = utf8;
            if (countBytes() != 0) {
                writeStringBytes(get());
            }
        }
    }
    @Override
    public void onReadBytes(BlockReader reader) throws IOException {
        if (reader.available() < 4) {
            return;
        }
        setBytesLength(calculateReadLength(reader), false);
        reader.readFully(getBytesInternal());
        onBytesChanged();
    }
    int calculateReadLength(BlockReader reader) throws IOException {
        if (reader.available() < 4) {
            return reader.available();
        }
        byte[] bytes = reader.getBuffer();
        if (bytes == null) {
            throw new IOException("Stream is closed");
        }
        int start = reader.getActualPosition();
        boolean utf8 = isUtf8();
        int prefix = prefixSize(bytes, start, utf8);
        long size = prefix + payloadSize(bytes, start, prefix, utf8) + (utf8 ? 1 : 2);
        if (size > reader.available()) {
            throw new EOFException("String exceeds reader bounds: " + size);
        }
        return (int) size;
    }
    @Override
    protected String decodeString(byte[] bytes) {
        return decodeString(bytes, mUtf8);
    }
    @Override
    protected byte[] encodeString(String str) {
        if (mUtf8) {
            return encodeUtf8ToBytes(str);
        } else {
            return encodeUtf16ToBytes(str);
        }
    }
    private String decodeString(byte[] encodedBytes, boolean isUtf8) {
        if (encodedBytes == null || encodedBytes.length < 2) {
            if (encodedBytes == null || encodedBytes.length == 0) {
                return null;
            }
            return "";
        }
        int offset = prefixSize(encodedBytes, 0, isUtf8);
        int length = (int) payloadSize(encodedBytes, 0, offset, isUtf8);
        if (!isUtf8) {
            return new String(encodedBytes, offset, length, StandardCharsets.UTF_16LE);
        }
        for (int i = offset, end = offset + length; i < end; i++) {
            if (encodedBytes[i] < 0) {
                try {
                    ByteBuffer buffer = ByteBuffer.wrap(encodedBytes, offset, length);
                    return StandardCharsets.UTF_8.newDecoder().decode(buffer).toString();
                } catch (CharacterCodingException ex) {
                    return tryThreeByteDecoder(encodedBytes, offset, length);
                }
            }
        }
        return new String(encodedBytes, offset, length, StandardCharsets.UTF_8);
    }
    private String tryThreeByteDecoder(byte[] bytes, int offset, int length) {
        try {
            ByteBuffer byteBuffer = ByteBuffer.wrap(bytes, offset, length);
            CharBuffer charBuffer = new ThreeByteCharsetDecoder().decode(byteBuffer);
            return charBuffer.toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, offset, length, StandardCharsets.UTF_8);
        }
    }
    public boolean hasStyle() {
        StyleItem styleItem = getStyle();
        if (styleItem != null) {
            return styleItem.hasSpans();
        }
        return false;
    }
    public StyleItem getStyle() {
        return mStyleItem;
    }
    public StyleItem getOrCreateStyle() {
        StyleItem styleItem = getStyle();
        if (styleItem == null) {
            styleItem = getParentInstance(StringPool.class).getStyleArray().createNext();
            linkStyleItemInternal(styleItem);
            styleItem = getStyle();
        }
        return styleItem;
    }
    public void linkStyleItemInternal(StyleItem styleItem) {
        if (styleItem == null) {
            throw new NullPointerException("Can not link null style item");
        }
        if (this.mStyleItem == styleItem) {
            return;
        }
        if (this.mStyleItem != null) {
            throw new IllegalStateException("Style item is already linked");
        }
        this.mStyleItem = styleItem;
        styleItem.setStringItemInternal(this);
    }
    public void unlinkStyleItemInternal(StyleItem styleItem) {
        if (this.mStyleItem == null) {
            return;
        }
        if (styleItem != this.mStyleItem) {
            throw new IllegalStateException("Wrong style item");
        }
        this.mStyleItem = null;
        styleItem.setStringItemInternal(null);
    }
    private void clearStyle() {
        StyleItem styleItem = getStyle();
        if (styleItem != null) {
            styleItem.clearStyle();
        }
    }
    public void transferReferences(StringItem source) {
        if (source == this || source == null || getParent() != source.getParent()) {
            return;
        }
        if (getIndex() < 0 || source.getIndex() < 0) {
            return;
        }
        Iterator<ReferenceItem> iterator = HashSetStore.clonedIterator(source.mReferencedSet);
        while (iterator.hasNext()) {
            ReferenceItem reference = iterator.next();
            if (isTransferable(reference)) {
                source.removeReference(reference);
                addReference(reference);
            }
        }
    }
    private boolean isTransferable(ReferenceItem referenceItem) {
        return !((referenceItem instanceof WeakStringReference));
    }
    public boolean merge(StringItem other) {
        if (!canMerge(other)) {
            return false;
        }
        clearStyle();
        set(other.get(), false);
        StyleItem otherStyle = other.getStyle();
        if (otherStyle != null && otherStyle.hasSpans()) {
            getOrCreateStyle().merge(otherStyle);
        }
        onStringChanged(null, getXml());
        return true;
    }
    boolean canMerge(StringItem stringItem) {
        if (stringItem == null || stringItem == this) {
            return false;
        }
        Block array1 = this.getParentInstance(StringItemList.class);
        Block array2 = stringItem.getParentInstance(StringItemList.class);
        return array1 != null && array2 != null && array1 != array2;
    }
    public boolean equalsValue(StyleDocument styled) {
        if (styled == null) {
            return isNull();
        }
        if (this.hasStyle()) {
            return styled.equals(getStyleDocument());
        } else if (!styled.hasElements()) {
            return ObjectsUtil.equals(getXml(), styled.getXml());
        }
        return false;
    }
    public boolean equalsValue(String value) {
        if (value == null) {
            return isNull();
        }
        return value.equals(getXml());
    }
    @Override
    public int compareTo(StringItem stringItem) {
        if (stringItem == null) {
            return -1;
        }
        if (stringItem == this) {
            return 0;
        }
        int i = compareStringValue(stringItem);
        if (i != 0) {
            return i;
        }
        return compareReferences(stringItem);
    }
    public int compareStringValue(StringItem stringItem) {
        int i = -1 * CompareUtil.compare(hasStyle(), stringItem.hasStyle());
        if (i != 0) {
            return i;
        }
        return CompareUtil.compare(get(), stringItem.get());
    }
    public int compareReferences(StringItem stringItem) {
        return CompareUtil.compare(stringItem.getReferencesSize(), this.getReferencesSize());
    }
    @Override
    public JSONObject toJson() {
        JSONObject jsonObject = new JSONObject();
        jsonObject.put(NAME_string, get());
        if (hasStyle()) {
            jsonObject.put(NAME_style, getStyle().toJson());
        }
        return jsonObject;
    }
    @Override
    public void fromJson(JSONObject json) {
        set(json);
    }
    @Override
    public String toString() {
        String xml = getXml();
        if (xml == null) {
            return getIndex() + ": NULL";
        }
        StringPool<?> stringPool = getParentInstance(StringPool.class);
        if (stringPool != null && !stringPool.isStringLinkLocked()) {
            return getIndex() + ": USED BY=" + getReferencesSize() + "{" + xml + "}";
        }
        return getIndex() + ":" + xml;
    }

    private static int prefixSize(byte[] bytes, int start, boolean utf8) {
        if (!utf8) {
            return bytes[start + 1] < 0 ? 4 : 2;
        }
        // The character count and byte count can have different widths.
        int charsSize = bytes[start] < 0 ? 2 : 1;
        return charsSize + (bytes[start + charsSize] < 0 ? 2 : 1);
    }
    private static long payloadSize(byte[] bytes, int start, int prefix, boolean utf8) {
        if (utf8) {
            int low = bytes[start + prefix - 1] & 0xff;
            int count = start + (bytes[start] < 0 ? 2 : 1);
            return bytes[count] < 0 ? ((bytes[count] & 0x7f) << 8) | low : low;
        }
        int chars = (bytes[start] & 0xff) | ((bytes[start + 1] & 0x7f) << 8);
        if (prefix == 4) {
            chars = (chars << 16) | ((bytes[start + 3] & 0xff) << 8) | (bytes[start + 2] & 0xff);
        }
        return 2L * chars;
    }
    static boolean isNullBytes(byte[] bytes) {
        if (bytes == null) {
            return true;
        }
        int length = bytes.length;
        if (length < 2) {
            return true;
        }
        for (int i = 2; i < length; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }


    private static byte[] encodeUtf8ToBytes(String str) {
        if (str == null || str.isEmpty()) {
            return new byte[3];
        }
        byte[] bytes = str.getBytes(StandardCharsets.UTF_8);
        // Preserve the writer's original mask and paired length widths.
        int prefix = (bytes.length & 0xff80) != 0 ? 4 : 2;
        byte[] result = new byte[prefix + bytes.length + 1];
        if (prefix == 4) {
            result[0] = (byte) (0x80 | (str.length() >>> 8));
            result[1] = (byte) str.length();
            result[2] = (byte) (0x80 | (bytes.length >>> 8));
            result[3] = (byte) bytes.length;
        } else {
            result[0] = (byte) str.length();
            result[1] = (byte) bytes.length;
        }
        System.arraycopy(bytes, 0, result, prefix, bytes.length);
        return result;
    }
    private static byte[] encodeUtf16ToBytes(String str) {
        if (str == null) {
            return null;
        }
        byte[] bytes = getUtf16Bytes(str);
        int chars = bytes.length / 2;
        int prefix = chars >= 0x8000 ? 4 : 2;
        byte[] result = new byte[prefix + bytes.length + 2];
        if (prefix == 4) {
            result[0] = (byte) (chars >>> 16);
            result[1] = (byte) (0x80 | (chars >>> 24));
        }
        result[prefix - 2] = (byte) chars;
        result[prefix - 1] = (byte) (chars >>> 8);
        System.arraycopy(bytes, 0, result, prefix, bytes.length);
        return result;
    }
    static byte[] getUtf16Bytes(String str) {
        return str.getBytes(StandardCharsets.UTF_16LE);
    }

    public static final String NAME_string = ObjectsUtil.of("string");
    public static final String NAME_style = ObjectsUtil.of("style");

    private static final Predicate<Object> NON_STYLE_INDEX = item ->
            !(item instanceof StyleItem.StyleIndexReference);
}
