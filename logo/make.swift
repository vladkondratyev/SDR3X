// Контуры логотипа SDR3X из Russo One с наклоном 8°, как у QSO-LOG. Запуск: swift make.swift russo_one.ttf
// Печатает два SVG-контура (SDR и 3X) и рисует PNG-иконки рядом с собой.
import Foundation
import CoreText
import CoreGraphics
import ImageIO

let url = URL(fileURLWithPath: CommandLine.arguments[1])
let desc = (CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as! [CTFontDescriptor])[0]
let font = CTFontCreateWithFontDescriptor(desc, 100, nil)
let sd = CGMutablePath(), r3x = CGMutablePath()
var x: CGFloat = 0
for (i, u) in Array("SDR3X".utf16).enumerated() {
    var ch = u, g = CGGlyph(0), adv = CGSize.zero
    CTFontGetGlyphsForCharacters(font, &ch, &g, 1)
    CTFontGetAdvancesForGlyphs(font, .horizontal, &g, &adv, 1)
    // ось y вниз, наклон вправо
    var t = CGAffineTransform(a: 1, b: 0, c: 0.14, d: -1, tx: x, ty: 0)
    (i < 3 ? sd : r3x).addPath(CTFontCreatePathForGlyph(font, g, &t)!)
    x += adv.width + 2
}
let all = CGMutablePath(); all.addPath(sd); all.addPath(r3x)
let box = all.boundingBoxOfPath
var move = CGAffineTransform(translationX: -box.minX, y: -box.minY)
let a = sd.copy(using: &move)!, b = r3x.copy(using: &move)!
func svg(_ p: CGPath) -> String {
    func n(_ v: CGFloat) -> String { String(format: "%g", (v * 100).rounded() / 100) }
    var s = ""
    p.applyWithBlock { e in
        let q = e.pointee.points
        switch e.pointee.type {
        case .moveToPoint: s += "M\(n(q[0].x)) \(n(q[0].y))"
        case .addLineToPoint: s += "L\(n(q[0].x)) \(n(q[0].y))"
        case .addQuadCurveToPoint: s += "Q\(n(q[0].x)) \(n(q[0].y)) \(n(q[1].x)) \(n(q[1].y))"
        case .addCurveToPoint: s += "C\(n(q[0].x)) \(n(q[0].y)) \(n(q[1].x)) \(n(q[1].y)) \(n(q[2].x)) \(n(q[2].y))"
        case .closeSubpath: s += "Z"
        @unknown default: break
        }
    }
    return s
}
print("SIZE \(box.width) \(box.height)"); print("SDR \(svg(a))"); print("3X \(svg(b))")

let ink = CGColor(srgbRed: 0x13/255, green: 0x20/255, blue: 0x2B/255, alpha: 1), blue = CGColor(srgbRed: 0x0B/255, green: 0x5C/255, blue: 0x96/255, alpha: 1)
/// share: доля ширины под надпись
func icon(_ size: Int, _ share: CGFloat, _ name: String) {
    let c = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    let s = CGFloat(size); c.setFillColor(CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1)); c.fill(CGRect(x: 0, y: 0, width: s, height: s))
    let k = s * share / box.width, total = box.height + 22
    c.translateBy(x: (s - box.width * k) / 2, y: s - (s - total * k) / 2); c.scaleBy(x: k, y: -k)
    c.setFillColor(ink); c.addPath(a); c.fillPath()
    c.setFillColor(blue); c.addPath(b); c.fillPath()
    c.addPath(CGPath(roundedRect: CGRect(x: 0, y: box.height + 14, width: box.width, height: 8), cornerWidth: 4, cornerHeight: 4, transform: nil)); c.fillPath()
    let d = CGImageDestinationCreateWithURL(URL(fileURLWithPath: name) as CFURL, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(d, c.makeImage()!, nil); CGImageDestinationFinalize(d)
}
icon(192, 0.78, "icon-192.png"); icon(512, 0.78, "icon-512.png")
