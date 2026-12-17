import Foundation
import ImageIO
import Photos
import UIKit

struct PreparedImage {
    let data: Data
    let mime: String
    let fileName: String
    let preview: UIImage
    let width: Int
    let height: Int
}

enum ImageUtils {

    /// Decodes a picture (EXIF orientation applied) and shrinks it so its height is at most `maxHeight`.
    /// PNGs stay PNG; everything else (JPEG, HEIC…) is sent as JPEG.
    static func prepare(_ data: Data, maxHeight: Int) throws -> PreparedImage {
        let isPNG = data.starts(with: [0x89, 0x50, 0x4E, 0x47])

        guard let src = CGImageSourceCreateWithData(data as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int,
              let h = props[kCGImagePropertyPixelHeight] as? Int else {
            throw ComfyError("That file isn't a picture this app can read.")
        }

        // Orientations 5–8 are rotated 90°, so width and height swap once applied.
        let orientation = props[kCGImagePropertyOrientation] as? Int ?? 1
        let (ow, oh) = orientation >= 5 ? (h, w) : (w, h)
        let longest = max(ow, oh)
        let target = oh > maxHeight
            ? Int((Double(longest) * Double(maxHeight) / Double(oh)).rounded(.down))
            : longest

        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: max(target, 1),
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, options as CFDictionary) else {
            throw ComfyError("Couldn't decode that picture.")
        }

        let image = UIImage(cgImage: cg)
        guard let out = isPNG ? image.pngData() : image.jpegData(compressionQuality: 0.95) else {
            throw ComfyError("Couldn't encode that picture.")
        }
        let stamp = Int(Date().timeIntervalSince1970 * 1000)
        return PreparedImage(
            data: out,
            mime: isPNG ? "image/png" : "image/jpeg",
            fileName: "comfyremote_\(stamp).\(isPNG ? "png" : "jpg")",
            preview: image,
            width: cg.width,
            height: cg.height
        )
    }

    /// Saves the server's original file to the photo library.
    static func saveToPhotos(_ data: Data, fileName: String) async throws {
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard status == .authorized || status == .limited else {
            throw ComfyError("Allow ComfyUI Remote to add photos in Settings → Privacy & Security → Photos.")
        }
        try await PHPhotoLibrary.shared().performChanges {
            let request = PHAssetCreationRequest.forAsset()
            let options = PHAssetResourceCreationOptions()
            options.originalFilename = fileName
            request.addResource(with: .photo, data: data, options: options)
        }
    }
}
