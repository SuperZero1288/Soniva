using System;
using System.IO;
using System.Runtime.InteropServices;

// Zero-dependency Windows 10/11 Media Foundation (mfplat.dll + mfreadwrite.dll) PCM16LE audio decoder.
// Allows Soniva Desktop on Windows to play YouTube Music (MP4/AAC, WebM/Opus), SoundCloud (MP3/AAC),
// and local MP3/M4A/FLAC/OGG/Opus out of the box even when FFmpeg is not installed.
internal static class SonivaWinDecoder {
    private const int MF_VERSION = 0x00020070;
    private const uint MF_SOURCE_READER_ALL_STREAMS = 0xFFFFFFFE;
    private const uint MF_SOURCE_READER_FIRST_AUDIO_STREAM = 0xFFFFFFFD;
    private const int MF_SOURCE_READERF_ERROR = 0x00000001;
    private const int MF_SOURCE_READERF_ENDOFSTREAM = 0x00000002;

    private static readonly Guid MF_MT_MAJOR_TYPE = new Guid("48eba18e-f8c9-4687-bf11-0a74c9f96a8f");
    private static readonly Guid MF_MT_SUBTYPE = new Guid("f7e34c9a-42e8-4714-b74b-cb29d72c35e5");
    private static readonly Guid MF_MT_AUDIO_NUM_CHANNELS = new Guid("37e48bf5-645e-4c5b-89de-ada9e29b696a");
    private static readonly Guid MF_MT_AUDIO_SAMPLES_PER_SECOND = new Guid("5faeeae7-0290-4c31-9e8a-c534f68d9dba");
    private static readonly Guid MF_MT_AUDIO_BITS_PER_SAMPLE = new Guid("f2deb57f-40fa-4764-aa33-ed4f2d1ff669");
    private static readonly Guid MFMediaType_Audio = new Guid("73647561-0000-0010-8000-00AA00389B71");
    private static readonly Guid MFAudioFormat_PCM = new Guid("00000001-0000-0010-8000-00AA00389B71");

    [StructLayout(LayoutKind.Explicit, Size = 24)]
    private struct PROPVARIANT {
        [FieldOffset(0)] public ushort vt;
        [FieldOffset(8)] public long hVal;
    }

    [DllImport("mfplat.dll", ExactSpelling = true)]
    private static extern int MFStartup(int version, int flags);

    [DllImport("mfplat.dll", ExactSpelling = true)]
    private static extern int MFShutdown();

    [DllImport("mfplat.dll", ExactSpelling = true)]
    private static extern int MFCreateMediaType(out IMFMediaType ppMFType);

    [DllImport("mfreadwrite.dll", ExactSpelling = true, CharSet = CharSet.Unicode)]
    private static extern int MFCreateSourceReaderFromURL(string pwszURL, IntPtr pAttributes, out IMFSourceReader ppSourceReader);

    [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("44ae0fa8-ea31-4109-8d2e-4cae4997c555")]
    private interface IMFMediaType {
        [PreserveSig] int GetItem([In] ref Guid guidKey, IntPtr pValue);
        [PreserveSig] int GetItemType([In] ref Guid guidKey, out int pType);
        [PreserveSig] int CompareItem([In] ref Guid guidKey, IntPtr Value, out bool pbResult);
        [PreserveSig] int Compare(IMFMediaType pTheirs, int MatchType, out bool pbResult);
        [PreserveSig] int GetUINT32([In] ref Guid guidKey, out uint punValue);
        [PreserveSig] int GetUINT64([In] ref Guid guidKey, out ulong punValue);
        [PreserveSig] int GetDouble([In] ref Guid guidKey, out double pfValue);
        [PreserveSig] int GetGUID([In] ref Guid guidKey, out Guid pguidValue);
        [PreserveSig] int GetStringLength([In] ref Guid guidKey, out uint pcchLength);
        [PreserveSig] int GetString([In] ref Guid guidKey, IntPtr pwszValue, uint cchBufSize, IntPtr pcchLength);
        [PreserveSig] int GetAllocatedString([In] ref Guid guidKey, out IntPtr ppwszValue, out uint pcchLength);
        [PreserveSig] int GetBlobSize([In] ref Guid guidKey, out uint pcbBlobSize);
        [PreserveSig] int GetBlob([In] ref Guid guidKey, IntPtr pBuf, uint cbBufSize, IntPtr pcbBlobSize);
        [PreserveSig] int GetAllocatedBlob([In] ref Guid guidKey, out IntPtr ppBuf, out uint pcbSize);
        [PreserveSig] int GetUnknown([In] ref Guid guidKey, [In] ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object ppv);
        [PreserveSig] int SetItem([In] ref Guid guidKey, IntPtr Value);
        [PreserveSig] int DeleteItem([In] ref Guid guidKey);
        [PreserveSig] int DeleteAllItems();
        [PreserveSig] int SetUINT32([In] ref Guid guidKey, uint unValue);
        [PreserveSig] int SetUINT64([In] ref Guid guidKey, ulong unValue);
        [PreserveSig] int SetDouble([In] ref Guid guidKey, double fValue);
        [PreserveSig] int SetGUID([In] ref Guid guidKey, [In] ref Guid guidValue);
        [PreserveSig] int SetString([In] ref Guid guidKey, [MarshalAs(UnmanagedType.LPWStr)] string wszValue);
        [PreserveSig] int SetBlob([In] ref Guid guidKey, IntPtr pBuf, uint cbBufSize);
        [PreserveSig] int SetUnknown([In] ref Guid guidKey, [MarshalAs(UnmanagedType.IUnknown)] object pUnknown);
        [PreserveSig] int LockStore();
        [PreserveSig] int UnlockStore();
        [PreserveSig] int GetCount(out uint pcItems);
        [PreserveSig] int GetItemByIndex(uint unIndex, out Guid pguidKey, IntPtr pValue);
        [PreserveSig] int CopyAllItems(IMFMediaType pDest);
    }

    [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("045FA593-8799-42b8-BC8D-8968C6453507")]
    private interface IMFMediaBuffer {
        [PreserveSig] int Lock(out IntPtr ppbBuffer, out uint pcbMaxLength, out uint pcbCurrentLength);
        [PreserveSig] int Unlock();
        [PreserveSig] int GetCurrentLength(out uint pcbCurrentLength);
        [PreserveSig] int SetCurrentLength(uint cbCurrentLength);
        [PreserveSig] int GetMaxLength(out uint pcbMaxLength);
    }

    [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("c40a00f2-b93a-4d80-ae8c-5a1c634f58e4")]
    private interface IMFSample {
        [PreserveSig] int GetItem([In] ref Guid guidKey, IntPtr pValue);
        [PreserveSig] int GetItemType([In] ref Guid guidKey, out int pType);
        [PreserveSig] int CompareItem([In] ref Guid guidKey, IntPtr Value, out bool pbResult);
        [PreserveSig] int Compare(IMFMediaType pTheirs, int MatchType, out bool pbResult);
        [PreserveSig] int GetUINT32([In] ref Guid guidKey, out uint punValue);
        [PreserveSig] int GetUINT64([In] ref Guid guidKey, out ulong punValue);
        [PreserveSig] int GetDouble([In] ref Guid guidKey, out double pfValue);
        [PreserveSig] int GetGUID([In] ref Guid guidKey, out Guid pguidValue);
        [PreserveSig] int GetStringLength([In] ref Guid guidKey, out uint pcchLength);
        [PreserveSig] int GetString([In] ref Guid guidKey, IntPtr pwszValue, uint cchBufSize, IntPtr pcchLength);
        [PreserveSig] int GetAllocatedString([In] ref Guid guidKey, out IntPtr ppwszValue, out uint pcchLength);
        [PreserveSig] int GetBlobSize([In] ref Guid guidKey, out uint pcbBlobSize);
        [PreserveSig] int GetBlob([In] ref Guid guidKey, IntPtr pBuf, uint cbBufSize, IntPtr pcbBlobSize);
        [PreserveSig] int GetAllocatedBlob([In] ref Guid guidKey, out IntPtr ppBuf, out uint pcbSize);
        [PreserveSig] int GetUnknown([In] ref Guid guidKey, [In] ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object ppv);
        [PreserveSig] int SetItem([In] ref Guid guidKey, IntPtr Value);
        [PreserveSig] int DeleteItem([In] ref Guid guidKey);
        [PreserveSig] int DeleteAllItems();
        [PreserveSig] int SetUINT32([In] ref Guid guidKey, uint unValue);
        [PreserveSig] int SetUINT64([In] ref Guid guidKey, ulong unValue);
        [PreserveSig] int SetDouble([In] ref Guid guidKey, double fValue);
        [PreserveSig] int SetGUID([In] ref Guid guidKey, [In] ref Guid guidValue);
        [PreserveSig] int SetString([In] ref Guid guidKey, [MarshalAs(UnmanagedType.LPWStr)] string wszValue);
        [PreserveSig] int SetBlob([In] ref Guid guidKey, IntPtr pBuf, uint cbBufSize);
        [PreserveSig] int SetUnknown([In] ref Guid guidKey, [MarshalAs(UnmanagedType.IUnknown)] object pUnknown);
        [PreserveSig] int LockStore();
        [PreserveSig] int UnlockStore();
        [PreserveSig] int GetCount(out uint pcItems);
        [PreserveSig] int GetItemByIndex(uint unIndex, out Guid pguidKey, IntPtr pValue);
        [PreserveSig] int CopyAllItems(IMFMediaType pDest);
        [PreserveSig] int GetSampleFlags(out uint pdwSampleFlags);
        [PreserveSig] int SetSampleFlags(uint dwSampleFlags);
        [PreserveSig] int GetSampleTime(out long phnsSampleTime);
        [PreserveSig] int SetSampleTime(long hnsSampleTime);
        [PreserveSig] int GetSampleDuration(out long phnsSampleDuration);
        [PreserveSig] int SetSampleDuration(long hnsSampleDuration);
        [PreserveSig] int GetBufferCount(out uint pdwBufferCount);
        [PreserveSig] int GetBufferByIndex(uint dwIndex, out IMFMediaBuffer ppBuffer);
        [PreserveSig] int ConvertToContiguousBuffer(out IMFMediaBuffer ppBuffer);
    }

    [ComImport, InterfaceType(ComInterfaceType.InterfaceIsIUnknown), Guid("70ae66f2-c809-4e4f-8915-bdcb406b7993")]
    private interface IMFSourceReader {
        [PreserveSig] int GetStreamSelection(uint dwStreamIndex, out bool pfSelected);
        [PreserveSig] int SetStreamSelection(uint dwStreamIndex, bool fSelected);
        [PreserveSig] int GetNativeMediaType(uint dwStreamIndex, uint dwMediaTypeIndex, out IMFMediaType ppMediaType);
        [PreserveSig] int GetCurrentMediaType(uint dwStreamIndex, out IMFMediaType ppMediaType);
        [PreserveSig] int SetCurrentMediaType(uint dwStreamIndex, IntPtr pdwReserved, IMFMediaType pMediaType);
        [PreserveSig] int SetCurrentPosition([In] ref Guid guidTimeFormat, [In] ref PROPVARIANT varPosition);
        [PreserveSig] int ReadSample(uint dwStreamIndex, uint dwControlFlags, out uint pdwActualStreamIndex, out int pdwStreamFlags, out long pllTimestamp, out IMFSample ppSample);
        [PreserveSig] int Flush(uint dwStreamIndex);
        [PreserveSig] int GetServiceForStream(uint dwStreamIndex, [In] ref Guid guidService, [In] ref Guid riid, out IntPtr ppvObject);
        [PreserveSig] int GetPresentationAttribute(uint dwStreamIndex, [In] ref Guid guidAttribute, IntPtr pvarAttribute);
    }

    private static void Check(int hr, string step) {
        if (hr < 0) throw new COMException(step + " failed: 0x" + hr.ToString("X8"), hr);
    }

    [MTAThread]
    public static int Main(string[] args) {
        if (args.Length < 1) return 2;
        string target = args[0];
        long startMs = 0;
        if (args.Length >= 2) long.TryParse(args[1], out startMs);

        Check(MFStartup(MF_VERSION, 0), "MFStartup");
        IMFSourceReader reader = null;
        try {
            Check(MFCreateSourceReaderFromURL(target, IntPtr.Zero, out reader), "MFCreateSourceReaderFromURL");
            reader.SetStreamSelection(MF_SOURCE_READER_ALL_STREAMS, false);
            Check(reader.SetStreamSelection(MF_SOURCE_READER_FIRST_AUDIO_STREAM, true), "SetStreamSelection");

            IMFMediaType pcm;
            Check(MFCreateMediaType(out pcm), "MFCreateMediaType");
            Guid major = MFMediaType_Audio, sub = MFAudioFormat_PCM;
            Guid kMajor = MF_MT_MAJOR_TYPE, kSub = MF_MT_SUBTYPE, kBits = MF_MT_AUDIO_BITS_PER_SAMPLE;
            Guid kSr = MF_MT_AUDIO_SAMPLES_PER_SECOND, kCh = MF_MT_AUDIO_NUM_CHANNELS;
            Check(pcm.SetGUID(ref kMajor, ref major), "SetMajor");
            Check(pcm.SetGUID(ref kSub, ref sub), "SetSub");
            Check(pcm.SetUINT32(ref kBits, 16), "SetBits");
            Check(reader.SetCurrentMediaType(MF_SOURCE_READER_FIRST_AUDIO_STREAM, IntPtr.Zero, pcm), "SetCurrentMediaType");
            Marshal.ReleaseComObject(pcm);

            IMFMediaType actual;
            Check(reader.GetCurrentMediaType(MF_SOURCE_READER_FIRST_AUDIO_STREAM, out actual), "GetCurrentMediaType");
            uint sr = 48000, ch = 2;
            actual.GetUINT32(ref kSr, out sr);
            actual.GetUINT32(ref kCh, out ch);
            Marshal.ReleaseComObject(actual);

            if (startMs > 0) {
                Guid empty = Guid.Empty;
                PROPVARIANT pv = new PROPVARIANT { vt = 20, hVal = startMs * 10000L };
                reader.SetCurrentPosition(ref empty, ref pv);
            }

            using (Stream stdout = Console.OpenStandardOutput()) {
                byte[] hdr = new byte[12];
                hdr[0] = (byte)'S'; hdr[1] = (byte)'P'; hdr[2] = (byte)'C'; hdr[3] = (byte)'M';
                BitConverter.GetBytes((int)sr).CopyTo(hdr, 4);
                BitConverter.GetBytes((short)Math.Min(2u, Math.Max(1u, ch))).CopyTo(hdr, 8);
                stdout.Write(hdr, 0, 12);
                stdout.Flush();

                byte[] managed = new byte[65536];
                while (true) {
                    uint streamIdx;
                    int flags;
                    long ts;
                    IMFSample sample;
                    int hr = reader.ReadSample(MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, out streamIdx, out flags, out ts, out sample);
                    if (hr < 0) break;
                    if ((flags & (MF_SOURCE_READERF_ERROR | MF_SOURCE_READERF_ENDOFSTREAM)) != 0) {
                        if (sample != null) Marshal.ReleaseComObject(sample);
                        break;
                    }
                    if (sample == null) continue;
                    IMFMediaBuffer buf = null;
                    try {
                        if (sample.ConvertToContiguousBuffer(out buf) >= 0 && buf != null) {
                            IntPtr ptr;
                            uint maxLen, curLen;
                            if (buf.Lock(out ptr, out maxLen, out curLen) >= 0) {
                                try {
                                    int total = (int)curLen;
                                    if (ch <= 2) {
                                        int off = 0;
                                        while (off < total) {
                                            int chunk = Math.Min(managed.Length, total - off);
                                            Marshal.Copy(IntPtr.Add(ptr, off), managed, 0, chunk);
                                            stdout.Write(managed, 0, chunk);
                                            off += chunk;
                                        }
                                    } else {
                                        int frameBytes = (int)ch * 2;
                                        int frames = total / frameBytes;
                                        int outIdx = 0;
                                        for (int f = 0; f < frames; f++) {
                                            short l = Marshal.ReadInt16(ptr, f * frameBytes);
                                            short r = Marshal.ReadInt16(ptr, f * frameBytes + 2);
                                            if (outIdx + 4 > managed.Length) { stdout.Write(managed, 0, outIdx); outIdx = 0; }
                                            managed[outIdx++] = (byte)(l & 0xFF);
                                            managed[outIdx++] = (byte)((l >> 8) & 0xFF);
                                            managed[outIdx++] = (byte)(r & 0xFF);
                                            managed[outIdx++] = (byte)((r >> 8) & 0xFF);
                                        }
                                        if (outIdx > 0) stdout.Write(managed, 0, outIdx);
                                    }
                                } finally {
                                    buf.Unlock();
                                }
                            }
                        }
                    } finally {
                        if (buf != null) Marshal.ReleaseComObject(buf);
                        Marshal.ReleaseComObject(sample);
                    }
                }
                stdout.Flush();
            }
            Environment.Exit(0);
            return 0;
        } catch (Exception ex) {
            Console.Error.WriteLine(ex.Message);
            Environment.Exit(1);
            return 1;
        }
    }
}
