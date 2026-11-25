using System.Security.Cryptography;
using System.Text;
using Org.BouncyCastle.Crypto.Agreement.JPake;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Utilities;

namespace AndroidRemote.Receiver.Services;

/// <summary>
/// Canonical serialization and cryptographic transcript helpers for J-PAKE (NIST_3072),
/// HKDF-SHA256 domain-separated key derivation, HMAC channel binding, and ECDSA P-256 auth.
/// </summary>
public static class PairingCryptoHelper
{
    public const string ProtocolVersion = "1";
    public const string ServerParticipantId = "server";
    public const string ClientParticipantId = "client";

    public static string EncodeUnsignedBigInt(BigInteger value) =>
        Convert.ToBase64String(BigIntegers.AsUnsignedByteArray(value));

    public static BigInteger DecodeUnsignedBigInt(string base64)
    {
        byte[] raw = Convert.FromBase64String(base64);
        if (raw.Length == 0 || raw.Length > 512)
        {
            throw new FormatException("Invalid BigInteger byte length.");
        }
        return new BigInteger(1, raw);
    }

    public static string EncodeSignedBigInt(BigInteger value) =>
        Convert.ToBase64String(value.ToByteArray());

    public static BigInteger DecodeSignedBigInt(string base64)
    {
        byte[] raw = Convert.FromBase64String(base64);
        if (raw.Length == 0 || raw.Length > 512)
        {
            throw new FormatException("Invalid BigInteger byte length.");
        }
        return new BigInteger(raw);
    }

    public static string EncodeRound1(JPakeRound1Payload p) => string.Join(",",
        EncodeUnsignedBigInt(p.Gx1),
        EncodeUnsignedBigInt(p.Gx2),
        EncodeUnsignedBigInt(p.KnowledgeProofForX1[0]),
        EncodeUnsignedBigInt(p.KnowledgeProofForX1[1]),
        EncodeUnsignedBigInt(p.KnowledgeProofForX2[0]),
        EncodeUnsignedBigInt(p.KnowledgeProofForX2[1]));

    public static JPakeRound1Payload DecodeRound1(string participantId, string encoded)
    {
        string[] parts = encoded.Split(',');
        if (parts.Length != 6)
        {
            throw new FormatException("Invalid Round 1 field count.");
        }
        return new JPakeRound1Payload(
            participantId,
            DecodeUnsignedBigInt(parts[0]),
            DecodeUnsignedBigInt(parts[1]),
            new[] { DecodeUnsignedBigInt(parts[2]), DecodeUnsignedBigInt(parts[3]) },
            new[] { DecodeUnsignedBigInt(parts[4]), DecodeUnsignedBigInt(parts[5]) });
    }

    public static string EncodeRound2(JPakeRound2Payload p) => string.Join(",",
        EncodeUnsignedBigInt(p.A),
        EncodeUnsignedBigInt(p.KnowledgeProofForX2s[0]),
        EncodeUnsignedBigInt(p.KnowledgeProofForX2s[1]));

    public static JPakeRound2Payload DecodeRound2(string participantId, string encoded)
    {
        string[] parts = encoded.Split(',');
        if (parts.Length != 3)
        {
            throw new FormatException("Invalid Round 2 field count.");
        }
        return new JPakeRound2Payload(
            participantId,
            DecodeUnsignedBigInt(parts[0]),
            new[] { DecodeUnsignedBigInt(parts[1]), DecodeUnsignedBigInt(parts[2]) });
    }

    public static (byte[] BindKey, byte[] CommitKey) DerivePairingKeys(
        BigInteger jpakeKeyingMaterial,
        string pairingSessionId,
        string txId)
    {
        byte[] ikm = BigIntegers.AsUnsignedByteArray(jpakeKeyingMaterial);
        try
        {
            byte[] salt = Encoding.UTF8.GetBytes($"AndroidRemote-PairSalt-v1|{pairingSessionId}|{txId}");
            byte[] bindKey = HKDF.DeriveKey(
                HashAlgorithmName.SHA256,
                ikm,
                32,
                salt,
                Encoding.UTF8.GetBytes("AndroidRemote-PairBindKey-v1"));
            byte[] commitKey = HKDF.DeriveKey(
                HashAlgorithmName.SHA256,
                ikm,
                32,
                salt,
                Encoding.UTF8.GetBytes("AndroidRemote-PairCommitKey-v1"));
            return (bindKey, commitKey);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(ikm);
        }
    }

    public static string Sha256HexLower(string utf8) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(utf8))).ToLowerInvariant();

    public static string Sha256HexLower(byte[] bytes) =>
        Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant();

    public static byte[] BuildClientBindTranscript(
        string pairingSessionId,
        string txId,
        string receiverId,
        string serverSpkiSha256Hex,
        string clientDeviceId,
        string clientPubKeySpkiSha256Hex,
        string r1ServerEncoded,
        string r1ClientEncoded,
        string r2ServerEncoded,
        string r2ClientEncoded)
    {
        string canonical = string.Join("\n",
            "AndroidRemote-PairClientBind-v1",
            $"ver={ProtocolVersion}",
            $"session={pairingSessionId}",
            $"tx={txId}",
            $"receiver_id={receiverId}",
            $"server_spki={serverSpkiSha256Hex.ToLowerInvariant()}",
            $"client_id={clientDeviceId}",
            $"client_spki={clientPubKeySpkiSha256Hex.ToLowerInvariant()}",
            $"r1s={Sha256HexLower(r1ServerEncoded)}",
            $"r1c={Sha256HexLower(r1ClientEncoded)}",
            $"r2s={Sha256HexLower(r2ServerEncoded)}",
            $"r2c={Sha256HexLower(r2ClientEncoded)}");
        return Encoding.UTF8.GetBytes(canonical);
    }

    public static byte[] BuildProofOfPossessionTranscript(
        string pairingSessionId,
        string txId,
        string receiverId,
        string serverSpkiSha256Hex,
        string clientDeviceId,
        string clientPubKeySpkiSha256Hex)
    {
        string canonical = string.Join("\n",
            "AndroidRemote-PairPoP-v1",
            $"ver={ProtocolVersion}",
            $"session={pairingSessionId}",
            $"tx={txId}",
            $"receiver_id={receiverId}",
            $"server_spki={serverSpkiSha256Hex.ToLowerInvariant()}",
            $"client_id={clientDeviceId}",
            $"client_spki={clientPubKeySpkiSha256Hex.ToLowerInvariant()}");
        return Encoding.UTF8.GetBytes(canonical);
    }

    public static byte[] BuildCommitTranscript(
        string roleTag,
        string pairingSessionId,
        string txId,
        string receiverId,
        string serverSpkiSha256Hex,
        string clientDeviceId,
        string clientPubKeySpkiSha256Hex)
    {
        string canonical = string.Join("\n",
            $"AndroidRemote-Pair{roleTag}-v1",
            $"ver={ProtocolVersion}",
            $"session={pairingSessionId}",
            $"tx={txId}",
            $"receiver_id={receiverId}",
            $"server_spki={serverSpkiSha256Hex.ToLowerInvariant()}",
            $"client_id={clientDeviceId}",
            $"client_spki={clientPubKeySpkiSha256Hex.ToLowerInvariant()}");
        return Encoding.UTF8.GetBytes(canonical);
    }

    public static byte[] BuildAuthChallengeTranscript(
        string serverSpkiSha256Hex,
        string receiverId,
        string clientDeviceId,
        string nonceBase64)
    {
        string canonical = string.Join("\n",
            "AndroidRemote-Auth-v1",
            $"ver={ProtocolVersion}",
            $"server_spki={serverSpkiSha256Hex.ToLowerInvariant()}",
            $"receiver_id={receiverId}",
            $"client_id={clientDeviceId}",
            $"nonce={nonceBase64}");
        return Encoding.UTF8.GetBytes(canonical);
    }

    public static byte[] ComputeHmacSha256(byte[] key, byte[] data) =>
        HMACSHA256.HashData(key, data);

    public static bool VerifyHmacSha256FixedTime(byte[] key, byte[] data, byte[] expectedTag)
    {
        if (expectedTag.Length != 32) return false;
        byte[] computed = HMACSHA256.HashData(key, data);
        return CryptographicOperations.FixedTimeEquals(computed, expectedTag);
    }
}
