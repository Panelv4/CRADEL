import AVFoundation
import CoreImage
import SwiftUI
import UIKit

/// Captures frames only while the user has opened the camera preview. No frames are saved.
final class FrameSink: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    private let lock = NSLock()
    private var frame: Data?
    private let imageContext = CIContext(options: nil)
    private var lastCapture = Date.distantPast

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer,
                       from connection: AVCaptureConnection) {
        guard Date().timeIntervalSince(lastCapture) >= 0.5,
              let pixel = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        lastCapture = Date()
        let image = CIImage(cvPixelBuffer: pixel)
        let scale = min(1.0, 768.0 / max(image.extent.width, image.extent.height))
        let scaled = image.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        guard let cg = imageContext.createCGImage(scaled, from: scaled.extent),
              let data = UIImage(cgImage: cg).jpegData(compressionQuality: 0.7) else { return }
        lock.lock(); frame = data; lock.unlock()
    }
    func latest() -> Data? { lock.lock(); defer { lock.unlock() }; return frame }
    func clear() { lock.lock(); frame = nil; lock.unlock() }
}

@MainActor
final class VisualCamera: ObservableObject {
    let session = AVCaptureSession()
    private let sink = FrameSink()
    private let queue = DispatchQueue(label: "cradel.visual.camera")
    private var generation = 0
    @Published var running = false
    @Published var message: String?

    func start() async {
        generation += 1
        let token = generation
        message = nil
        let granted: Bool
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: granted = true
        case .notDetermined: granted = await AVCaptureDevice.requestAccess(for: .video)
        default: granted = false
        }
        guard token == generation else { return }
        guard granted else {
            message = "Camera access is off. Enable it in iOS Settings → CRADEL → Camera."
            return
        }
        guard let camera = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back)
                ?? AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: camera) else {
            message = "No usable camera is available (the simulator has no camera)."
            return
        }
        let output = AVCaptureVideoDataOutput()
        output.alwaysDiscardsLateVideoFrames = true
        output.setSampleBufferDelegate(sink, queue: queue)
        session.beginConfiguration()
        for old in session.inputs { session.removeInput(old) }
        for old in session.outputs { session.removeOutput(old) }
        guard session.canAddInput(input), session.canAddOutput(output) else {
            session.commitConfiguration()
            message = "Could not configure the camera."
            return
        }
        session.addInput(input); session.addOutput(output)
        session.sessionPreset = .medium
        session.commitConfiguration()
        running = true
        let capture = session
        queue.async { capture.startRunning() }
    }

    func stop() {
        generation += 1
        running = false
        let capture = session
        let frames = sink
        queue.async { capture.stopRunning(); frames.clear() }
    }
    func frame() -> Data? { running ? sink.latest() : nil }
}

struct CameraPreview: UIViewRepresentable {
    let session: AVCaptureSession
    final class Preview: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }
    func makeUIView(context: Context) -> Preview {
        let view = Preview()
        view.previewLayer.videoGravity = .resizeAspectFill
        view.previewLayer.session = session
        return view
    }
    func updateUIView(_ view: Preview, context: Context) { view.previewLayer.session = session }
}
