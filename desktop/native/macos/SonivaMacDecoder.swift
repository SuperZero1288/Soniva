import Foundation
import AudioToolbox
import Darwin

// Zero-dependency Universal macOS (arm64 + x86_64) CoreAudio / AudioToolbox 32-bit IEEE Float decoder.
// Matches SonivaWinDecoder's 20-byte "SPF2" protocol so macOS plays YouTube Music (ADTS AAC / M4A),
// SoundCloud (Progressive MP3 / HLS AAC+MP3), and local M4A/MP3/FLAC/ALAC/WAV/AIFF out of the box
// with ZERO FFmpeg installation and full 32-bit float precision feeding Soniva's 64-bit DSP pipeline.

private let kNeedMoreData: OSStatus = 0x736F6E76 // 'sonv'

private func writeExact(_ fd: Int32, _ ptr: UnsafeRawPointer, _ count: Int) -> Bool {
    var written = 0
    while written < count {
        let n = Darwin.write(fd, ptr.advanced(by: written), count - written)
        if n < 0 {
            if errno == EINTR { continue }
            return false
        }
        if n == 0 { return false }
        written += n
    }
    return true
}

private func writeSpf2Header(sampleRate: Int32, channels: Int16, durationMs: Int64) -> Bool {
    var hdr = Data(count: 20)
    hdr[0] = 0x53 // 'S'
    hdr[1] = 0x50 // 'P'
    hdr[2] = 0x46 // 'F'
    hdr[3] = 0x32 // '2'
    var sr = sampleRate.littleEndian
    var ch = channels.littleEndian
    var bits = Int16(32).littleEndian
    var dur = durationMs.littleEndian
    hdr.replaceSubrange(4..<8, with: Data(bytes: &sr, count: 4))
    hdr.replaceSubrange(8..<10, with: Data(bytes: &ch, count: 2))
    hdr.replaceSubrange(10..<12, with: Data(bytes: &bits, count: 2))
    hdr.replaceSubrange(12..<20, with: Data(bytes: &dur, count: 8))
    return hdr.withUnsafeBytes { raw in
        guard let base = raw.baseAddress else { return false }
        return writeExact(STDOUT_FILENO, base, 20)
    }
}

private func fileTypeHint(urlString: String, contentType: String) -> AudioFileTypeID {
    let ct = contentType.lowercased()
    let path = (URL(string: urlString)?.path ?? urlString).lowercased()
    if ct.contains("aac") || path.hasSuffix(".aac") || path.hasSuffix(".adts") {
        return kAudioFileAAC_ADTSType
    }
    if ct.contains("mpeg") || ct.contains("mp3") || path.hasSuffix(".mp3") {
        return kAudioFileMP3Type
    }
    if ct.contains("mp4") || ct.contains("m4a") || path.hasSuffix(".m4a") || path.hasSuffix(".mp4") {
        return kAudioFileM4AType
    }
    if ct.contains("flac") || path.hasSuffix(".flac") {
        return kAudioFileFLACType
    }
    if ct.contains("wav") || path.hasSuffix(".wav") {
        return kAudioFileWAVEType
    }
    if ct.contains("aiff") || path.hasSuffix(".aif") || path.hasSuffix(".aiff") {
        return kAudioFileAIFFType
    }
    return 0
}

private func makeFloatClientASBD(sampleRate: Double, channels: UInt32) -> AudioStreamBasicDescription {
    let ch = max(UInt32(1), min(UInt32(2), channels))
    let bytesPerFrame = ch * 4
    return AudioStreamBasicDescription(
        mSampleRate: sampleRate,
        mFormatID: kAudioFormatLinearPCM,
        mFormatFlags: kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked,
        mBytesPerPacket: bytesPerFrame,
        mFramesPerPacket: 1,
        mBytesPerFrame: bytesPerFrame,
        mChannelsPerFrame: ch,
        mBitsPerChannel: 32,
        mReserved: 0
    )
}

private func decodeExtAudioFile(_ extFile: ExtAudioFileRef, startMs: Int64, probeOnly: Bool) -> Int32 {
    var fileASBD = AudioStreamBasicDescription()
    var propSize = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
    let stFmt = ExtAudioFileGetProperty(extFile, kExtAudioFileProperty_FileDataFormat, &propSize, &fileASBD)
    guard stFmt == noErr else {
        fputs("ExtAudioFileGetProperty(FileDataFormat) failed: \(stFmt)\n", stderr)
        return 1
    }

    let sr = (fileASBD.mSampleRate >= 8000.0 && fileASBD.mSampleRate <= 192000.0) ? fileASBD.mSampleRate : 48000.0
    let outCh = max(UInt32(1), min(UInt32(2), fileASBD.mChannelsPerFrame))

    var totalFrames: Int64 = 0
    var lenSize = UInt32(MemoryLayout<Int64>.size)
    var durationMs: Int64 = 0
    if ExtAudioFileGetProperty(extFile, kExtAudioFileProperty_FileLengthFrames, &lenSize, &totalFrames) == noErr,
       totalFrames > 0 {
        durationMs = Int64((Double(totalFrames) * 1000.0 / sr).rounded())
    }

    if probeOnly {
        print(durationMs)
        fflush(stdout)
        return 0
    }

    var clientASBD = makeFloatClientASBD(sampleRate: sr, channels: outCh)
    let stClient = ExtAudioFileSetProperty(
        extFile,
        kExtAudioFileProperty_ClientDataFormat,
        UInt32(MemoryLayout<AudioStreamBasicDescription>.size),
        &clientASBD
    )
    guard stClient == noErr else {
        fputs("ExtAudioFileSetProperty(ClientDataFormat) failed: \(stClient)\n", stderr)
        return 1
    }

    if startMs > 0 {
        let targetFrame = Int64((Double(startMs) * sr) / 1000.0)
        _ = ExtAudioFileSeek(extFile, targetFrame)
    }

    guard writeSpf2Header(sampleRate: Int32(sr.rounded()), channels: Int16(outCh), durationMs: durationMs) else {
        return 0
    }

    let chunkFrames: UInt32 = 4096
    let bytesPerFrame = Int(outCh) * 4
    var pcmBuf = [UInt8](repeating: 0, count: Int(chunkFrames) * bytesPerFrame)

    while true {
        var framesToRead = chunkFrames
        let stRead: OSStatus = pcmBuf.withUnsafeMutableBytes { rawBuf in
            var abl = AudioBufferList(
                mNumberBuffers: 1,
                mBuffers: AudioBuffer(
                    mNumberChannels: outCh,
                    mDataByteSize: UInt32(rawBuf.count),
                    mData: rawBuf.baseAddress
                )
            )
            return ExtAudioFileRead(extFile, &framesToRead, &abl)
        }
        if stRead != noErr {
            fputs("ExtAudioFileRead failed: \(stRead)\n", stderr)
            return 1
        }
        if framesToRead == 0 { break }
        let byteLen = Int(framesToRead) * bytesPerFrame
        let ok = pcmBuf.withUnsafeBytes { rawBuf in
            guard let base = rawBuf.baseAddress else { return false }
            return writeExact(STDOUT_FILENO, base, byteLen)
        }
        if !ok { break }
    }
    return 0
}

// MARK: - HTTP Range Random-Access Reader (AudioFileOpenWithCallbacks -> ExtAudioFile)

private final class HttpRangeSource {
    let url: URL
    let session: URLSession
    var totalSize: Int64 = -1
    var contentType: String = ""
    var supportsRange: Bool = false

    private let blockSize = 131_072 // 128 KB blocks
    private let maxCachedBlocks = 8
    private var cache: [Int64: Data] = [:]
    private var lruOrder: [Int64] = []

    init(url: URL) {
        self.url = url
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 120
        cfg.httpMaximumConnectionsPerHost = 2
        cfg.requestCachePolicy = .reloadIgnoringLocalCacheData
        self.session = URLSession(configuration: cfg)
    }

    func probe() -> Bool {
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("bytes=0-\(blockSize - 1)", forHTTPHeaderField: "Range")
        let sem = DispatchSemaphore(value: 0)
        var ok = false
        let task = session.dataTask(with: req) { [weak self] data, resp, err in
            defer { sem.signal() }
            guard let self = self, err == nil, let http = resp as? HTTPURLResponse else { return }
            self.contentType = http.value(forHTTPHeaderField: "Content-Type") ?? ""
            if http.statusCode == 206 {
                self.supportsRange = true
                if let cr = http.value(forHTTPHeaderField: "Content-Range"),
                   let slash = cr.lastIndex(of: "/") {
                    let tail = String(cr[cr.index(after: slash)...]).trimmingCharacters(in: .whitespaces)
                    if let sz = Int64(tail), sz > 0 { self.totalSize = sz }
                }
                if let d = data, !d.isEmpty {
                    self.putBlock(0, d)
                }
                ok = self.totalSize > 0
            } else if http.statusCode == 200 {
                if let clStr = http.value(forHTTPHeaderField: "Content-Length"),
                   let cl = Int64(clStr), cl > 0 {
                    self.totalSize = cl
                    if let d = data, Int64(d.count) == cl {
                        self.putBlock(0, d)
                    }
                    ok = true
                }
            }
        }
        task.resume()
        sem.wait()
        return ok
    }

    private func putBlock(_ idx: Int64, _ data: Data) {
        cache[idx] = data
        if let i = lruOrder.firstIndex(of: idx) { lruOrder.remove(at: i) }
        lruOrder.append(idx)
        while lruOrder.count > maxCachedBlocks {
            let old = lruOrder.removeFirst()
            cache.removeValue(forKey: old)
        }
    }

    private func fetchBlock(_ idx: Int64) -> Data? {
        if let hit = cache[idx] { return hit }
        guard totalSize > 0 else { return nil }
        let start = idx * Int64(blockSize)
        if start >= totalSize { return Data() }
        let end = min(totalSize - 1, start + Int64(blockSize) - 1)
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("bytes=\(start)-\(end)", forHTTPHeaderField: "Range")
        let sem = DispatchSemaphore(value: 0)
        var result: Data?
        let task = session.dataTask(with: req) { data, resp, err in
            defer { sem.signal() }
            guard err == nil, let http = resp as? HTTPURLResponse,
                  (http.statusCode == 206 || http.statusCode == 200),
                  let d = data else { return }
            result = d
        }
        task.resume()
        sem.wait()
        if let d = result {
            putBlock(idx, d)
        }
        return result
    }

    func read(at position: Int64, count: Int, into dest: UnsafeMutableRawPointer) -> Int? {
        guard totalSize > 0 else { return nil }
        if position < 0 { return nil }
        if position >= totalSize { return 0 }
        let want = min(count, Int(min(Int64(count), totalSize - position)))
        var copied = 0
        var curPos = position
        while copied < want {
            let bIdx = curPos / Int64(blockSize)
            let bOff = Int(curPos % Int64(blockSize))
            guard let blk = fetchBlock(bIdx) else { return copied > 0 ? copied : nil }
            if bOff >= blk.count { break }
            let take = min(want - copied, blk.count - bOff)
            blk.withUnsafeBytes { raw in
                guard let base = raw.baseAddress else { return }
                memcpy(dest.advanced(by: copied), base.advanced(by: bOff), take)
            }
            copied += take
            curPos += Int64(take)
        }
        return copied
    }

    func close() {
        session.invalidateAndCancel()
    }
}

private func decodeHttpRange(_ source: HttpRangeSource, urlString: String, startMs: Int64, probeOnly: Bool) -> Int32? {
    let ctx = Unmanaged.passUnretained(source).toOpaque()
    let readProc: AudioFile_ReadProc = { clientData, position, requestCount, buffer, actualCount in
        let src = Unmanaged<HttpRangeSource>.fromOpaque(clientData).takeUnretainedValue()
        guard let n = src.read(at: position, count: Int(requestCount), into: buffer) else {
            actualCount.pointee = 0
            return kAudioFileNotOpenError
        }
        actualCount.pointee = UInt32(n)
        return noErr
    }
    let sizeProc: AudioFile_GetSizeProc = { clientData in
        let src = Unmanaged<HttpRangeSource>.fromOpaque(clientData).takeUnretainedValue()
        return src.totalSize
    }

    let primaryHint = fileTypeHint(urlString: urlString, contentType: source.contentType)
    var hints: [AudioFileTypeID] = []
    if primaryHint != 0 { hints.append(primaryHint) }
    if primaryHint == kAudioFileM4AType { hints.append(kAudioFileMPEG4Type) }
    hints.append(0)

    var afid: AudioFileID?
    for h in hints {
        let st = AudioFileOpenWithCallbacks(ctx, readProc, nil, sizeProc, nil, h, &afid)
        if st == noErr, afid != nil { break }
        afid = nil
    }
    guard let openedAfid = afid else { return nil }
    defer { AudioFileClose(openedAfid) }

    var extFile: ExtAudioFileRef?
    let stWrap = ExtAudioFileWrapAudioFileID(openedAfid, false, &extFile)
    guard stWrap == noErr, let openedExt = extFile else { return nil }
    defer { ExtAudioFileDispose(openedExt) }

    return decodeExtAudioFile(openedExt, startMs: startMs, probeOnly: probeOnly)
}

// MARK: - Sequential HTTP Streaming Decoder (AudioFileStreamOpen + AudioConverter -> Float32 SPF2)

private final class StreamingDecoder: NSObject, URLSessionDataDelegate {
    private let urlString: String
    private let startMs: Int64
    private let probeOnly: Bool
    private var streamID: AudioFileStreamID?
    private var converter: AudioConverterRef?
    private var outCh: UInt32 = 2
    private var outSr: Double = 48000.0
    private var headerWritten = false
    private var skipFramesRemaining: Int64 = 0
    private var writeFailed = false
    private var streamFailed = false
    private var pcmBuf = [UInt8](repeating: 0, count: 4096 * 2 * 4)

    // Heap-pinned single-packet storage for AudioConverterFillComplexBuffer callback (safe across Swift ABI!)
    private var pendingPackets: [(Data, AudioStreamPacketDescription)] = []
    private var pendingIndex: Int = 0
    private var packetSlab: UnsafeMutableRawPointer?
    private var packetSlabCap: Int = 0
    private let activePacketDescPtr = UnsafeMutablePointer<AudioStreamPacketDescription>.allocate(capacity: 1)

    private let doneSem = DispatchSemaphore(value: 0)
    private var session: URLSession?
    private var dataTask: URLSessionDataTask?

    init(urlString: String, startMs: Int64, probeOnly: Bool) {
        self.urlString = urlString
        self.startMs = startMs
        self.probeOnly = probeOnly
        self.activePacketDescPtr.initialize(to: AudioStreamPacketDescription())
    }

    deinit {
        if let slab = packetSlab { slab.deallocate() }
        activePacketDescPtr.deinitialize(count: 1)
        activePacketDescPtr.deallocate()
    }

    private func stagePacket(_ data: Data, _ desc: AudioStreamPacketDescription) -> (UnsafeMutableRawPointer?, UInt32) {
        let len = data.count
        if len > packetSlabCap {
            if let old = packetSlab { old.deallocate() }
            let nextCap = max(len, 4096)
            packetSlab = UnsafeMutableRawPointer.allocate(byteCount: nextCap, alignment: 8)
            packetSlabCap = nextCap
        }
        if let slab = packetSlab, len > 0 {
            data.withUnsafeBytes { raw in
                if let base = raw.baseAddress { memcpy(slab, base, len) }
            }
        }
        activePacketDescPtr.pointee = desc
        return (packetSlab, UInt32(len))
    }

    func run(url: URL) -> Int32 {
        let hint = fileTypeHint(urlString: urlString, contentType: "")
        let selfPtr = Unmanaged.passUnretained(self).toOpaque()
        let propProc: AudioFileStream_PropertyListenerProc = { clientData, afs, propID, _ in
            let dec = Unmanaged<StreamingDecoder>.fromOpaque(clientData).takeUnretainedValue()
            dec.onProperty(afs: afs, propID: propID)
        }
        let pktProc: AudioFileStream_PacketsProc = { clientData, numBytes, numPackets, inputData, pktDescs in
            let dec = Unmanaged<StreamingDecoder>.fromOpaque(clientData).takeUnretainedValue()
            dec.onPackets(numBytes: numBytes, numPackets: numPackets, inputData: inputData, pktDescs: pktDescs)
        }
        let stOpen = AudioFileStreamOpen(selfPtr, propProc, pktProc, hint, &streamID)
        guard stOpen == noErr, streamID != nil else {
            fputs("AudioFileStreamOpen failed: \(stOpen)\n", stderr)
            return 1
        }
        defer {
            if let conv = converter { AudioConverterDispose(conv) }
            if let sid = streamID { AudioFileStreamClose(sid) }
            session?.invalidateAndCancel()
        }

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 0
        cfg.requestCachePolicy = .reloadIgnoringLocalCacheData
        let q = OperationQueue()
        q.maxConcurrentOperationCount = 1
        let s = URLSession(configuration: cfg, delegate: self, delegateQueue: q)
        session = s
        let task = s.dataTask(with: url)
        dataTask = task
        task.resume()
        doneSem.wait()

        if probeOnly {
            print(0)
            fflush(stdout)
            return 0
        }
        return (streamFailed && !headerWritten) ? 1 : 0
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        if let http = response as? HTTPURLResponse, http.statusCode >= 400 {
            streamFailed = true
            completionHandler(.cancel)
            doneSem.signal()
            return
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !writeFailed, !streamFailed, let sid = streamID else {
            dataTask.cancel()
            return
        }
        data.withUnsafeBytes { raw in
            guard let base = raw.baseAddress, raw.count > 0 else { return }
            let st = AudioFileStreamParseBytes(sid, UInt32(raw.count), base, [])
            if st != noErr {
                fputs("AudioFileStreamParseBytes failed: \(st)\n", stderr)
                streamFailed = true
                dataTask.cancel()
            }
        }
        if probeOnly && headerWritten {
            dataTask.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if error != nil && !writeFailed && !probeOnly && !headerWritten {
            streamFailed = true
        }
        doneSem.signal()
    }

    private func onProperty(afs: AudioFileStreamID, propID: AudioFileStreamPropertyID) {
        guard propID == kAudioFileStreamProperty_ReadyToProducePackets else { return }
        var inASBD = AudioStreamBasicDescription()
        var sz = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        guard AudioFileStreamGetProperty(afs, kAudioFileStreamProperty_DataFormat, &sz, &inASBD) == noErr else {
            streamFailed = true
            return
        }
        outSr = (inASBD.mSampleRate >= 8000.0 && inASBD.mSampleRate <= 192000.0) ? inASBD.mSampleRate : 48000.0
        outCh = max(UInt32(1), min(UInt32(2), inASBD.mChannelsPerFrame))
        var outASBD = makeFloatClientASBD(sampleRate: outSr, channels: outCh)

        var conv: AudioConverterRef?
        let stNew = AudioConverterNew(&inASBD, &outASBD, &conv)
        guard stNew == noErr, let openedConv = conv else {
            fputs("AudioConverterNew failed: \(stNew)\n", stderr)
            streamFailed = true
            return
        }

        // Attach magic cookie (AAC ASC / FLAC header) when present
        var cookieSize: UInt32 = 0
        var writable: DarwinBoolean = false
        if AudioFileStreamGetPropertyInfo(afs, kAudioFileStreamProperty_MagicCookieData, &cookieSize, &writable) == noErr,
           cookieSize > 0 {
            var cookie = [UInt8](repeating: 0, count: Int(cookieSize))
            if AudioFileStreamGetProperty(afs, kAudioFileStreamProperty_MagicCookieData, &cookieSize, &cookie) == noErr {
                _ = AudioConverterSetProperty(openedConv, kAudioConverterDecompressionMagicCookie, cookieSize, &cookie)
            }
        }
        converter = openedConv
        pcmBuf = [UInt8](repeating: 0, count: 4096 * Int(outCh) * 4)
        if startMs > 0 {
            skipFramesRemaining = Int64((Double(startMs) * outSr) / 1000.0)
        }
        if !probeOnly && !headerWritten {
            headerWritten = true
            if !writeSpf2Header(sampleRate: Int32(outSr.rounded()), channels: Int16(outCh), durationMs: 0) {
                writeFailed = true
                dataTask?.cancel()
            }
        } else if probeOnly {
            headerWritten = true
        }
    }

    private func onPackets(numBytes: UInt32, numPackets: UInt32, inputData: UnsafeRawPointer,
                           pktDescs: UnsafeMutablePointer<AudioStreamPacketDescription>?) {
        guard !writeFailed, !streamFailed, !probeOnly, let conv = converter else { return }
        pendingPackets.removeAll(keepingCapacity: true)
        pendingIndex = 0
        if let descs = pktDescs {
            for i in 0..<Int(numPackets) {
                let d = descs[i]
                let off = Int(d.mStartOffset)
                let len = Int(d.mDataByteSize)
                guard off >= 0, len > 0, off + len <= Int(numBytes) else { continue }
                let slice = Data(bytes: inputData.advanced(by: off), count: len)
                let relDesc = AudioStreamPacketDescription(
                    mStartOffset: 0,
                    mVariableFramesInPacket: d.mVariableFramesInPacket,
                    mDataByteSize: d.mDataByteSize
                )
                pendingPackets.append((slice, relDesc))
            }
        } else if numBytes > 0 {
            let slice = Data(bytes: inputData, count: Int(numBytes))
            let desc = AudioStreamPacketDescription(
                mStartOffset: 0,
                mVariableFramesInPacket: 0,
                mDataByteSize: numBytes
            )
            pendingPackets.append((slice, desc))
        }

        let inputProc: AudioConverterComplexInputDataProc = { _, ioNumberDataPackets, ioData, outDataPacketDescription, userData in
            guard let u = userData else {
                ioNumberDataPackets.pointee = 0
                return kNeedMoreData
            }
            let dec = Unmanaged<StreamingDecoder>.fromOpaque(u).takeUnretainedValue()
            guard dec.pendingIndex < dec.pendingPackets.count else {
                ioNumberDataPackets.pointee = 0
                return kNeedMoreData
            }
            let (pktData, pktDesc) = dec.pendingPackets[dec.pendingIndex]
            dec.pendingIndex += 1
            let (ptr, len) = dec.stagePacket(pktData, pktDesc)
            ioNumberDataPackets.pointee = 1
            ioData.pointee.mNumberBuffers = 1
            ioData.pointee.mBuffers.mNumberChannels = dec.outCh
            ioData.pointee.mBuffers.mDataByteSize = len
            ioData.pointee.mBuffers.mData = ptr
            if let outDesc = outDataPacketDescription {
                outDesc.pointee = dec.activePacketDescPtr
            }
            return noErr
        }

        let selfPtr = Unmanaged.passUnretained(self).toOpaque()
        let bytesPerFrame = Int(outCh) * 4

        while pendingIndex < pendingPackets.count && !writeFailed {
            var outFrames: UInt32 = 4096
            let st: OSStatus = pcmBuf.withUnsafeMutableBytes { rawBuf in
                var abl = AudioBufferList(
                    mNumberBuffers: 1,
                    mBuffers: AudioBuffer(
                        mNumberChannels: outCh,
                        mDataByteSize: UInt32(rawBuf.count),
                        mData: rawBuf.baseAddress
                    )
                )
                return AudioConverterFillComplexBuffer(conv, inputProc, selfPtr, &outFrames, &abl, nil)
            }
            if outFrames > 0 {
                var emitFrames = Int(outFrames)
                var frameOff = 0
                if skipFramesRemaining > 0 {
                    let drop = Int(min(Int64(emitFrames), skipFramesRemaining))
                    skipFramesRemaining -= Int64(drop)
                    frameOff = drop
                    emitFrames -= drop
                }
                if emitFrames > 0 {
                    let byteOff = frameOff * bytesPerFrame
                    let byteLen = emitFrames * bytesPerFrame
                    let ok = pcmBuf.withUnsafeBytes { rawBuf in
                        guard let base = rawBuf.baseAddress else { return false }
                        return writeExact(STDOUT_FILENO, base.advanced(by: byteOff), byteLen)
                    }
                    if !ok {
                        writeFailed = true
                        dataTask?.cancel()
                        break
                    }
                }
            }
            if st == kNeedMoreData { break }
            if st != noErr { break }
        }
    }
}

// MARK: - Main Entrypoint

@main
enum SonivaMacDecoderMain {
    static func main() {
        exit(runDecoderMain())
    }
}

private func runDecoderMain() -> Int32 {
    signal(SIGPIPE, SIG_IGN)
    let args = CommandLine.arguments
    guard args.count >= 2 else { return 2 }

    let probeOnly = args.count >= 3 && args[1] == "--probe"
    let target = probeOnly ? args[2] : args[1]
    let startMs: Int64 = (!probeOnly && args.count >= 3) ? (Int64(args[2]) ?? 0) : 0

    if !probeOnly {
        // Exit immediately if parent JVM's stdin pipe closes (only watch real pipes, never /dev/null or regular files).
        var st = stat()
        if fstat(STDIN_FILENO, &st) == 0 && (st.st_mode & S_IFMT) == S_IFIFO {
            let watcher = Thread {
                var buf = [UInt8](repeating: 0, count: 16)
                while true {
                    let n = Darwin.read(STDIN_FILENO, &buf, buf.count)
                    if n <= 0 { _exit(0) }
                }
            }
            watcher.start()
        }
    }

    if target.hasPrefix("http://") || target.hasPrefix("https://") {
        guard let url = URL(string: target) else {
            fputs("Invalid URL: \(target)\n", stderr)
            return 1
        }
        let rangeSrc = HttpRangeSource(url: url)
        if rangeSrc.probe() {
            defer { rangeSrc.close() }
            if let rc = decodeHttpRange(rangeSrc, urlString: target, startMs: startMs, probeOnly: probeOnly) {
                return rc
            }
        } else {
            rangeSrc.close()
        }
        let streamer = StreamingDecoder(urlString: target, startMs: startMs, probeOnly: probeOnly)
        return streamer.run(url: url)
    }

    let fileURL: URL
    if target.lowercased().hasPrefix("file://"), let parsed = URL(string: target) {
        fileURL = parsed
    } else {
        fileURL = URL(fileURLWithPath: target)
    }

    var extFile: ExtAudioFileRef?
    let stOpen = ExtAudioFileOpenURL(fileURL as CFURL, &extFile)
    guard stOpen == noErr, let opened = extFile else {
        fputs("ExtAudioFileOpenURL failed (\(stOpen)) for \(fileURL.path)\n", stderr)
        return 1
    }
    defer { ExtAudioFileDispose(opened) }
    return decodeExtAudioFile(opened, startMs: startMs, probeOnly: probeOnly)
}
