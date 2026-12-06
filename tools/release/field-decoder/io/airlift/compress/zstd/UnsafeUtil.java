/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified for BookedOS: the original reached memory through sun.misc.Unsafe. This copy keeps the decoder's
 * (base, address) style but every base is a byte[] and every access goes through a bounds-checked VarHandle view,
 * so it runs the same on a desktop JVM and on Android's runtime, and a malformed input can only end in an exception.
 */
package io.airlift.compress.zstd;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

final class UnsafeUtil
{
    /** Addresses are byte[] indexes plus this offset (any constant works: the decoder only ever adds and subtracts). */
    public static final int ARRAY_BYTE_BASE_OFFSET = 16;

    public static final ArrayAccess UNSAFE = new ArrayAccess();

    private UnsafeUtil() {}

    static final class ArrayAccess
    {
        private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
        private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
        private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

        private static byte[] array(Object base)
        {
            if (!(base instanceof byte[])) {
                throw new IllegalArgumentException("only byte arrays are supported");
            }
            return (byte[]) base;
        }

        private static int index(long address)
        {
            return Math.toIntExact(address - ARRAY_BYTE_BASE_OFFSET);
        }

        public byte getByte(Object base, long address)
        {
            return array(base)[index(address)];
        }

        public void putByte(Object base, long address, byte value)
        {
            array(base)[index(address)] = value;
        }

        public short getShort(Object base, long address)
        {
            return (short) SHORT.get(array(base), index(address));
        }

        public void putShort(Object base, long address, short value)
        {
            SHORT.set(array(base), index(address), value);
        }

        public int getInt(Object base, long address)
        {
            return (int) INT.get(array(base), index(address));
        }

        public void putInt(Object base, long address, int value)
        {
            INT.set(array(base), index(address), value);
        }

        public long getLong(Object base, long address)
        {
            return (long) LONG.get(array(base), index(address));
        }

        public void putLong(Object base, long address, long value)
        {
            LONG.set(array(base), index(address), value);
        }

        public void copyMemory(Object srcBase, long srcAddress, Object dstBase, long dstAddress, long length)
        {
            System.arraycopy(array(srcBase), index(srcAddress), array(dstBase), index(dstAddress), Math.toIntExact(length));
        }
    }
}
