using System;
using System.IO;
using System.Runtime.InteropServices;

// Zero-dependency Windows 10/11 Media Foundation (mfplat.dll + mfreadwrite.dll) 32-bit IEEE Float audio decoder.
// Outputs full-precision 32-bit float ("SPCF") so YouTube Music (Opus/AAC), SoundCloud (AAC/MP3), and local
// FLAC/MP3/M4A/OGG/Opus enter Soniva's 64-bit EQ / DSEE / Sinc resampler pipeline with zero 16-bit truncation.
internal static class SonivaWinDecoder {
    private const int MF_VERSION = 0x00020070;
    private const uint MF_SOURCE_READER_ALL_STREAMS = 0xFFFFFFFE;
    private const uint MF_SOURCE_READER_FIRST_AUDIO_STREAM = 0xFFFFFFFD;
    private const uint MF_SOURCE_READER_MEDIASOURCE = 0xFFFFFFFF;
    private const int MF_SOURCE_READERF_ERROR = 0x00000001;
    private const int MF_SOURCE_READERF_ENDOFSTREAM = 0x00000002;
    private const int MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED = 0x00000010;

    private static readonly Guid MF_MT_MAJOR_TYPE = new Guid("48eba18e-f8c9-4687-bf11-0a74c9f96a8f");
    private static readonly Guid MF_MT_SUBTYPE = new Guid("f7e34c9a-42e8-4714-b74b-cb29d72c35e5");
    private static readonly Guid MF_MT_AUDIO_NUM_CHANNELS = new Guid("37e48bf5-645e-4c5b-89de-ada9e29b696a");
    private static readonly Guid MF_MT_AUDIO_SAMPLES_PER_SECOND = new Guid("5faeeae7-0290-4c31-9e8a-c534f68d9dba");
    private static readonly Guid MF_MT_AUDIO_BITS_PER_SAMPLE = new Guid("f2deb57f-40fa-4764-aa33-ed4f2d1ff669");
    private static readonly Guid MF_PD_DURATION = new Guid("6c990d33-bb8e-477a-8598-0d5d96fcd88a");
    private static readonly Guid MFMediaType_Audio = new Guid("73647561-0000-0010-8000-00AA00389B71");
    private static readonly Guid MFAudioFormat_PCM = new Guid("00000001-0000-0010-8000-00AA00389B71");
    private static readonly Guid MFAudioFormat_Float = new Guid("00000003-0000-0010-8000-00AA00389B71");

    [StructLayout(LayoutKind.Explicit, Size = 24)]
    private struct PROPVARIANT {
        [FieldOffset(0)] public ushort vt;
        [FieldOffset(8)] public long hVal;
    }

    [DllImport("mfplat.dll", ExactSpelling = true)]
    private static extern int MFStartup(int version, int flags);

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

    private static bool TrySetAudioOutput(IMFSourceReader reader, Guid subtype, uint bits) {
        IMFMediaType mt;
        if (MFCreateMediaType(out mt) < 0 || mt == null) return false;
        try {
            Guid major = MFMediaType_Audio;
            Guid kMajor = MF_MT_MAJOR_TYPE, kSub = MF_MT_SUBTYPE, kBits = MF_MT_AUDIO_BITS_PER_SAMPLE;
            if (mt.SetGUID(ref kMajor, ref major) < 0) return false;
            if (mt.SetGUID(ref kSub, ref subtype) < 0) return false;
            if (mt.SetUINT32(ref kBits, bits) < 0) return false;
            return reader.SetCurrentMediaType(MF_SOURCE_READER_FIRST_AUDIO_STREAM, IntPtr.Zero, mt) >= 0;
        } finally {
            Marshal.ReleaseComObject(mt);
        }
    }

    private static long TryReadDurationMs(IMFSourceReader reader) {
        IntPtr pvPtr = Marshal.AllocHGlobal(24);
        try {
            Marshal.WriteInt64(pvPtr, 0, 0L);
            Marshal.WriteInt64(pvPtr, 8, 0L);
            Marshal.WriteInt64(pvPtr, 16, 0L);
            Guid kDur = MF_PD_DURATION;
            if (reader.GetPresentationAttribute(MF_SOURCE_READER_MEDIASOURCE, ref kDur, pvPtr) >= 0) {
                ushort vt = (ushort)Marshal.ReadInt16(pvPtr, 0);
                // VT_UI8 (21) or VT_I8 (20) — 100-nanosecond units
                if (vt == 21 || vt == 20) {
                    long hns = Marshal.ReadInt64(pvPtr, 8);
                    if (hns > 0) return hns / 10000L;
                }
            }
        } catch {
        } finally {
            Marshal.FreeHGlobal(pvPtr);
        }
        return 0L;
    }

    [MTAThread]
    public static int Main(string[] args) {
        if (args.Length < 1) return 2;
        bool probeOnly = args.Length >= 2 && args[0] == "--probe";
        string target = probeOnly ? args[1] : args[0];
        long startMs = 0;
        if (!probeOnly && args.Length >= 2) long.TryParse(args[1], out startMs);

        if (!probeOnly) {
            // Watch parent stdin EOF so decoder exits immediately instead of leaking as an orphan if java.exe crashes!
            var watch = new System.Threading.Thread(() => {
                try {
                    using (var stdin = Console.OpenStandardInput()) {
                        var b = new byte[16];
                        while (stdin.Read(b, 0, b.Length) > 0) { }
                    }
                } catch { }
                Environment.Exit(0);
            }) { IsBackground = true };
            watch.Start();
        }

        Check(MFStartup(MF_VERSION, 0), "MFStartup");
        IMFSourceReader reader = null;
        try {
            Check(MFCreateSourceReaderFromURL(target, IntPtr.Zero, out reader), "MFCreateSourceReaderFromURL");
            long durationMs = TryReadDurationMs(reader);
            if (probeOnly) {
                Console.Out.WriteLine(durationMs);
                Console.Out.Flush();
                Environment.Exit(0);
                return 0;
            }
            reader.SetStreamSelection(MF_SOURCE_READER_ALL_STREAMS, false);
            Check(reader.SetStreamSelection(MF_SOURCE_READER_FIRST_AUDIO_STREAM, true), "SetStreamSelection");

            // Prefer 32-bit IEEE Float ("SPF2") for full dynamic range & zero quantization before DSP; fallback to 16-bit PCM ("SPM2").
            bool isFloat = TrySetAudioOutput(reader, MFAudioFormat_Float, 32);
            if (!isFloat) {
                if (!TrySetAudioOutput(reader, MFAudioFormat_PCM, 16)) {
                    throw new COMException("Failed to negotiate Float32 or PCM16 output media type");
                }
            }

            Guid kSr = MF_MT_AUDIO_SAMPLES_PER_SECOND, kCh = MF_MT_AUDIO_NUM_CHANNELS;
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

            int bytesPerSample = isFloat ? 4 : 2;
            short outCh = (short)Math.Min(2u, Math.Max(1u, ch));
            long targetHns = startMs > 0 ? startMs * 10000L : 0L;
            bool headerWritten = false;

            using (Stream stdout = Console.OpenStandardOutput()) {
                byte[] managed = new byte[65536];
                Action writeHeader = () => {
                    if (headerWritten) return;
                    headerWritten = true;
                    outCh = (short)Math.Min(2u, Math.Max(1u, ch));
                    // 20-byte v2 header: magic[4] ("SPF2"/"SPM2") + sr[4] + ch[2] + bits[2] + durationMs[8]
                    byte[] hdr = new byte[20];
                    hdr[0] = (byte)'S'; hdr[1] = (byte)'P'; hdr[2] = isFloat ? (byte)'F' : (byte)'M'; hdr[3] = (byte)'2';
                    BitConverter.GetBytes((int)sr).CopyTo(hdr, 4);
                    BitConverter.GetBytes(outCh).CopyTo(hdr, 8);
                    BitConverter.GetBytes((short)(bytesPerSample * 8)).CopyTo(hdr, 10);
                    BitConverter.GetBytes(durationMs).CopyTo(hdr, 12);
                    stdout.Write(hdr, 0, 20);
                    stdout.Flush();
                };

                while (true) {
                    uint streamIdx;
                    int flags;
                    long ts;
                    IMFSample sample;
                    int hr = reader.ReadSample(MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, out streamIdx, out flags, out ts, out sample);
                    if (hr < 0) break;
                    if ((flags & MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED) != 0 && !headerWritten) {
                        IMFMediaType updated;
                        if (reader.GetCurrentMediaType(MF_SOURCE_READER_FIRST_AUDIO_STREAM, out updated) >= 0 && updated != null) {
                            try {
                                updated.GetUINT32(ref kSr, out sr);
                                updated.GetUINT32(ref kCh, out ch);
                            } finally {
                                Marshal.ReleaseComObject(updated);
                            }
                        }
                    }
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
                                    int srcFrameBytes = Math.Max(1, (int)ch) * bytesPerSample;
                                    int total = ((int)curLen / srcFrameBytes) * srcFrameBytes;
                                    int skipBytes = 0;

                                    // Sample-exact seek trim: MF SetCurrentPosition lands on the preceding
                                    // WebM/MP4 keyframe (up to 4-10s early); discard pre-roll frames < targetHns!
                                    if (targetHns > 0 && ts >= 0 && sr > 0 && total > 0) {
                                        long frames = total / srcFrameBytes;
                                        long durHns = (frames * 10000000L) / sr;
                                        if (ts + durHns <= targetHns) {
                                            continue;
                                        }
                                        if (ts < targetHns) {
                                            long skipFrames = ((targetHns - ts) * sr) / 10000000L;
                                            if (skipFrames > 0) {
                                                if (skipFrames >= frames) continue;
                                                skipBytes = (int)skipFrames * srcFrameBytes;
                                            }
                                        }
                                        targetHns = 0; // First post-seek sample aligned; stream remaining frames verbatim
                                    }

                                    writeHeader();
                                    int remTotal = total - skipBytes;
                                    if (remTotal <= 0) continue;
                                    IntPtr startPtr = IntPtr.Add(ptr, skipBytes);
                                    if (ch <= 2) {
                                        int off = 0;
                                        while (off < remTotal) {
                                            int chunk = Math.Min(managed.Length, remTotal - off);
                                            Marshal.Copy(IntPtr.Add(startPtr, off), managed, 0, chunk);
                                            stdout.Write(managed, 0, chunk);
                                            off += chunk;
                                        }
                                    } else {
                                        // Downmix >2ch surround cleanly by extracting front L/R pair
                                        int dstFrameBytes = 2 * bytesPerSample;
                                        int frames = remTotal / srcFrameBytes;
                                        int outIdx = 0;
                                        for (int f = 0; f < frames; f++) {
                                            if (outIdx + dstFrameBytes > managed.Length) {
                                                stdout.Write(managed, 0, outIdx);
                                                outIdx = 0;
                                            }
                                            Marshal.Copy(IntPtr.Add(startPtr, f * srcFrameBytes), managed, outIdx, dstFrameBytes);
                                            outIdx += dstFrameBytes;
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
                writeHeader();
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
