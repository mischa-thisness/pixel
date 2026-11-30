import Foundation
import CryptoKit

struct InputMsg: Decodable {
    let mode: String
    let key_hex: String
    let plaintext: String?
    let nonce_hex: String?
    let ciphertext_hex: String?
    let tag_hex: String?
}

func hexToData(_ hex: String) -> Data {
    var data = Data()
    var idx = hex.startIndex
    while idx < hex.endIndex {
        let next = hex.index(idx, offsetBy: 2)
        let byte = UInt8(hex[idx..<next], radix: 16)!
        data.append(byte)
        idx = next
    }
    return data
}

func dataToHex(_ data: Data) -> String {
    return data.map { String(format: "%02x", $0) }.joined()
}

let raw = FileHandle.standardInput.readDataToEndOfFile()
let msg = try JSONDecoder().decode(InputMsg.self, from: raw)
let key = SymmetricKey(data: hexToData(msg.key_hex))

if msg.mode == "seal" {
    let pt = (msg.plaintext ?? "").data(using: .utf8)!
    let sealed = try AES.GCM.seal(pt, using: key)
    let out: [String: String] = [
        "nonce_hex": dataToHex(Data(sealed.nonce)),
        "ciphertext_hex": dataToHex(sealed.ciphertext),
        "tag_hex": dataToHex(sealed.tag)
    ]
    print(String(data: try JSONSerialization.data(withJSONObject: out), encoding: .utf8)!)
} else if msg.mode == "open" {
    let nonce = try AES.GCM.Nonce(data: hexToData(msg.nonce_hex!))
    let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: hexToData(msg.ciphertext_hex!), tag: hexToData(msg.tag_hex!))
    let pt = try AES.GCM.open(box, using: key)
    let out = ["plaintext": String(data: pt, encoding: .utf8)!]
    print(String(data: try JSONSerialization.data(withJSONObject: out), encoding: .utf8)!)
} else {
    fputs("Unknown mode\n", stderr)
    exit(1)
}
