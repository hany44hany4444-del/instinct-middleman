"""AES-256-GCM in pure Python (stdlib only).

The phone encrypts with the platform's AES-GCM; this module has to produce and
accept exactly the same bytes, so it is written to the standard: AES-256 key
expansion, CTR mode from J0+1, GHASH over AAD and ciphertext, 128-bit tag.

Only the forward AES cipher is needed for GCM, so there is no inverse S-box and
no inverse MixColumns here. Verified against NIST GCM test vectors and against
the Kotlin implementation on the phone side (see selftest/).
"""


def _xtime(a):
    a <<= 1
    if a & 0x100:
        a = (a ^ 0x11B) & 0xFF
    return a & 0xFF


def _gmul(a, b):
    result = 0
    for _ in range(8):
        if b & 1:
            result ^= a
        a = _xtime(a)
        b >>= 1
    return result


def _build_sbox():
    sbox = [0] * 256
    p = 1
    q = 1
    while True:
        p = (p ^ ((p << 1) & 0xFF) ^ (0x1B if p & 0x80 else 0)) & 0xFF
        q ^= (q << 1) & 0xFF
        q ^= (q << 2) & 0xFF
        q ^= (q << 4) & 0xFF
        q &= 0xFF
        if q & 0x80:
            q ^= 0x09
        x = q
        for shift in (1, 2, 3, 4):
            x ^= ((q << shift) | (q >> (8 - shift))) & 0xFF
        sbox[p] = (x ^ 0x63) & 0xFF
        if p == 1:
            break
    sbox[0] = 0x63
    return sbox


SBOX = _build_sbox()
RCON = [0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1B, 0x36, 0x6C, 0xD8, 0xAB, 0x4D]


class AES256:
    """Encrypt-only AES-256 block cipher."""

    def __init__(self, key):
        if len(key) != 32:
            raise ValueError("AES-256 needs a 32-byte key")
        self.rounds = 14
        self.round_keys = self._expand(key)

    def _expand(self, key):
        words = [list(key[i:i + 4]) for i in range(0, 32, 4)]
        for i in range(8, 4 * (self.rounds + 1)):
            temp = list(words[i - 1])
            if i % 8 == 0:
                temp = temp[1:] + temp[:1]
                temp = [SBOX[b] for b in temp]
                temp[0] ^= RCON[i // 8 - 1]
            elif i % 8 == 4:
                temp = [SBOX[b] for b in temp]
            words.append([words[i - 8][j] ^ temp[j] for j in range(4)])
        return [sum(words[4 * r:4 * r + 4], []) for r in range(self.rounds + 1)]

    def encrypt_block(self, block):
        state = [block[i] ^ self.round_keys[0][i] for i in range(16)]
        for rnd in range(1, self.rounds):
            state = [SBOX[b] for b in state]
            state = self._shift_rows(state)
            state = self._mix_columns(state)
            state = [state[i] ^ self.round_keys[rnd][i] for i in range(16)]
        state = [SBOX[b] for b in state]
        state = self._shift_rows(state)
        return bytes([state[i] ^ self.round_keys[self.rounds][i] for i in range(16)])

    @staticmethod
    def _shift_rows(s):
        return [
            s[0], s[5], s[10], s[15],
            s[4], s[9], s[14], s[3],
            s[8], s[13], s[2], s[7],
            s[12], s[1], s[6], s[11],
        ]

    @staticmethod
    def _mix_columns(s):
        out = [0] * 16
        for c in range(4):
            i = 4 * c
            a0, a1, a2, a3 = s[i], s[i + 1], s[i + 2], s[i + 3]
            out[i] = _gmul(a0, 2) ^ _gmul(a1, 3) ^ a2 ^ a3
            out[i + 1] = a0 ^ _gmul(a1, 2) ^ _gmul(a2, 3) ^ a3
            out[i + 2] = a0 ^ a1 ^ _gmul(a2, 2) ^ _gmul(a3, 3)
            out[i + 3] = _gmul(a0, 3) ^ a1 ^ a2 ^ _gmul(a3, 2)
        return out


def _ghash_mul(x, y):
    z = 0
    v = y
    for i in range(128):
        if (x >> (127 - i)) & 1:
            z ^= v
        if v & 1:
            v = (v >> 1) ^ 0xE1000000000000000000000000000000
        else:
            v >>= 1
    return z


class AESGCM:
    def __init__(self, key):
        self.aes = AES256(key)
        self.h = int.from_bytes(self.aes.encrypt_block(bytes(16)), "big")

    def _ghash(self, aad, ciphertext):
        y = 0
        for chunk in (aad, ciphertext):
            padded = chunk + b"\x00" * ((16 - len(chunk) % 16) % 16)
            for i in range(0, len(padded), 16):
                y = _ghash_mul(y ^ int.from_bytes(padded[i:i + 16], "big"), self.h)
        lengths = (len(aad) * 8).to_bytes(8, "big") + (len(ciphertext) * 8).to_bytes(8, "big")
        return _ghash_mul(y ^ int.from_bytes(lengths, "big"), self.h)

    def _ctr(self, iv, data):
        counter = int.from_bytes(iv, "big")
        out = bytearray()
        for i in range(0, len(data), 16):
            counter = (counter & ~0xFFFFFFFF) | ((counter + 1) & 0xFFFFFFFF)
            stream = self.aes.encrypt_block(counter.to_bytes(16, "big"))
            block = data[i:i + 16]
            out.extend(bytes([block[j] ^ stream[j] for j in range(len(block))]))
        return bytes(out)

    def _j0(self, iv):
        if len(iv) == 12:
            return iv + b"\x00\x00\x00\x01"
        # Not used by this project: nonces are always 12 bytes.
        raise ValueError("only 96-bit nonces are supported")

    def encrypt(self, nonce, plaintext, aad):
        j0 = self._j0(nonce)
        ciphertext = self._ctr(j0, plaintext)
        tag = self._ghash(aad, ciphertext) ^ int.from_bytes(self.aes.encrypt_block(j0), "big")
        return ciphertext + tag.to_bytes(16, "big")

    def decrypt(self, nonce, data, aad):
        if len(data) < 16:
            raise ValueError("ciphertext too short")
        j0 = self._j0(nonce)
        ciphertext, tag = data[:-16], data[-16:]
        expected = self._ghash(aad, ciphertext) ^ int.from_bytes(self.aes.encrypt_block(j0), "big")
        if not _constant_time_equals(expected.to_bytes(16, "big"), tag):
            raise ValueError("authentication failed")
        return self._ctr(j0, ciphertext)


def _constant_time_equals(a, b):
    if len(a) != len(b):
        return False
    diff = 0
    for x, y in zip(a, b):
        diff |= x ^ y
    return diff == 0
