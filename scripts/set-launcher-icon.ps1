param(
    [Parameter(Mandatory=$true)][string]$Executable,
    [Parameter(Mandatory=$true)][string]$Icon
)
$ErrorActionPreference = 'Stop'
if (!('NativeCoreLauncherIcon' -as [type])) {
    Add-Type -TypeDefinition @"
using System;
using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;

public static class NativeCoreLauncherIcon
{
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr BeginUpdateResource(string file, bool deleteExisting);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool UpdateResource(IntPtr handle, IntPtr type, IntPtr name,
        ushort language, byte[] bytes, uint size);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool EndUpdateResource(IntPtr handle, bool discard);

    // The pinned Windows platform launcher uses RT_GROUP_ICON 2000, en-US.
    public static void Replace(string executable, string icon)
    {
        byte[] source = File.ReadAllBytes(icon);
        using (var reader = new BinaryReader(new MemoryStream(source)))
        using (var group = new MemoryStream())
        using (var writer = new BinaryWriter(group))
        {
            var reserved = reader.ReadUInt16();
            var type = reader.ReadUInt16();
            var count = reader.ReadUInt16();
            if (reserved != 0 || type != 1 || count == 0 || source.Length < 6 + 16 * count)
                throw new InvalidDataException("Expected a Windows ICO file.");

            writer.Write(reserved);
            writer.Write(type);
            writer.Write(count);
            IntPtr handle = BeginUpdateResource(executable, false);
            if (handle == IntPtr.Zero) throw new Win32Exception();
            bool discard = true;
            try
            {
                for (int index = 1; index <= count; index++)
                {
                    writer.Write(reader.ReadBytes(12));
                    int length = BitConverter.ToInt32(source, 6 + 16 * (index - 1) + 8);
                    int offset = reader.ReadInt32();
                    if (length <= 0 || offset < 6 + 16 * count || offset > source.Length - length)
                        throw new InvalidDataException("Invalid ICO image bounds.");
                    byte[] image = new byte[length];
                    Buffer.BlockCopy(source, offset, image, 0, length);
                    Write(handle, 3, index, image);
                    writer.Write((ushort)index);
                }
                Write(handle, 14, 2000, group.ToArray());
                discard = false;
            }
            finally
            {
                if (!EndUpdateResource(handle, discard) && !discard)
                    throw new Win32Exception();
            }
        }
    }

    private static void Write(IntPtr handle, int type, int id, byte[] bytes)
    {
        if (!UpdateResource(handle, (IntPtr)type, (IntPtr)id, 1033, bytes, (uint)bytes.Length))
            throw new Win32Exception();
    }
}
"@
}
[NativeCoreLauncherIcon]::Replace(
    (Resolve-Path -LiteralPath $Executable).Path,
    (Resolve-Path -LiteralPath $Icon).Path)
