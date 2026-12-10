const FILTER_LABELS: Record<string, string> = {
  "Adobe.PPKLite": "Adobe 默认公钥安全处理器",
  "Adobe.PPKMS": "Adobe Windows 证书存储处理器",
  "Entrust.PPKEF": "Entrust 公钥安全处理器",
  "CICI.SignIt": "CICI 签章安全处理器",
  "VERISIGN.PPKVS": "VeriSign 签章处理器",
};

const SUB_FILTER_LABELS: Record<string, string> = {
  "adbe.pkcs7.detached":
    "PKCS#7 分离式签名（CMS 签名内容不含原文，原文摘要由 SignedAttributes 计算）",
  "adbe.pkcs7.sha1": "PKCS#7 传统 SHA-1 签名（早期规范，直接签名 SHA-1 摘要）",
  "ETSI.CAdES.detached": "PAdES / ETSI CAdES 分离式签名（含 ESS signingCertificate 签名属性）",
  "ETSI.RFC3161": "RFC 3161 文档级时间戳签名（保护至当前修订的不可否认时间证据）",
  "adbe.x509.rsa_sha1": "原始 X.509 RSA-SHA1 签名（/Cert + PKCS#1 裸签名，非 CMS 容器）",
};

const DIGEST_OID_LABELS: Record<string, string> = {
  "1.3.14.3.2.26": "SHA-1（传统摘要算法，160 位）",
  "2.16.840.1.101.3.4.2.1": "SHA-256（SHA-2 家族，256 位，主流安全标准）",
  "2.16.840.1.101.3.4.2.2": "SHA-384（SHA-2 家族，384 位）",
  "2.16.840.1.101.3.4.2.3": "SHA-512（SHA-2 家族，512 位）",
  "1.2.156.10197.1.401": "SM3（国密密码杂凑算法，256 位）",
  "1.2.840.113549.2.5": "MD5（已淘汰的 128 位摘要算法）",
};

const MECHANISM_OID_LABELS: Record<string, string> = {
  "1.2.840.113549.1.1.1": "RSA 公钥加密/PKCS#1 v1.5 签名",
  "1.2.840.113549.1.1.5": "SHA-1 with RSA（PKCS#1 v1.5）",
  "1.2.840.113549.1.1.11": "SHA-256 with RSA（PKCS#1 v1.5）",
  "1.2.840.113549.1.1.12": "SHA-384 with RSA（PKCS#1 v1.5）",
  "1.2.840.113549.1.1.13": "SHA-512 with RSA（PKCS#1 v1.5）",
  "1.2.840.113549.1.1.10": "RSASSA-PSS 概率签名方案",
  "1.2.840.10045.4.3.2": "ECDSA with SHA-256（椭圆曲线签名）",
  "1.2.840.10045.4.3.3": "ECDSA with SHA-384（椭圆曲线签名）",
  "1.2.840.10045.4.3.4": "ECDSA with SHA-512（椭圆曲线签名）",
  "1.2.156.10197.1.501": "SM2 椭圆曲线数字签名（搭配 SM3 摘要）",
  "1.2.156.10197.1.301.1": "SM2 数字签名算法",
};

const KEY_USAGE_LABELS: Record<string, string> = {
  digitalSignature: "数字签名（验证实体签名与数据完整性）",
  nonRepudiation: "不可否认性 / 内容承诺（常用于法律效力电子签章）",
  keyEncipherment: "密钥加密（用于加密传输会话密钥）",
  dataEncipherment: "数据加密（直接加密用户数据）",
  keyAgreement: "密钥协商（DH / ECDH 密钥交换）",
  keyCertSign: "签发证书（仅 CA 机构证书使用）",
  cRLSign: "签发吊销列表（CRL 签名）",
  encipherOnly: "仅限密钥协商时加密",
  decipherOnly: "仅限密钥协商时解密",
};

const EKU_OID_LABELS: Record<string, string> = {
  "1.3.6.1.5.5.7.3.1": "TLS 服务端身份认证（serverAuth）",
  "1.3.6.1.5.5.7.3.2": "TLS 客户端身份认证（clientAuth）",
  "1.3.6.1.5.5.7.3.3": "代码签名（codeSigning）",
  "1.3.6.1.5.5.7.3.4": "安全电子邮件（emailProtection）",
  "1.3.6.1.5.5.7.3.8": "可信时间戳签名（timeStamping）",
  "1.3.6.1.5.5.7.3.9": "OCSP 在线证书状态响应签名（ocspSigning）",
  "1.2.840.113583.1.1.5": "Adobe PDF 真实文档签名（Authentic Documents）",
  "1.3.6.1.4.1.311.10.3.12": "Microsoft 文档签名（Document Signing）",
};

const DOC_MDP_LABELS: Record<number, string> = {
  1: "禁止任何后续修改（P=1）",
  2: "仅允许填写表单、实例化模板与附加签名（P=2）",
  3: "允许批注、填表与附加签名（P=3）",
};

export function explainFilter(filter: string | null): string {
  if (!filter) return "未声明签名处理器";
  return FILTER_LABELS[filter] ?? `自定义或第三方签名处理器（${filter}）`;
}

export function explainSubFilter(subFilter: string | null): string {
  if (!subFilter) return "未声明编码格式子类型";
  return SUB_FILTER_LABELS[subFilter] ?? `自定义签名格式（${subFilter}）`;
}

export function explainPdfDate(rawDate: string | null): string {
  if (!rawDate) return "未在字典中声明时间";
  const match = rawDate
    .trim()
    .match(/^D:(\d{4})(\d{2})?(\d{2})?(\d{2})?(\d{2})?(\d{2})?([Zz]|[+-]\d{2}'?\d{2}'?)?/);
  if (!match) return "非标准 PDF D: 时间串，按原始字符串保留";
  const [, year, month = "01", day = "01", hour = "00", minute = "00", second = "00", tz = ""] =
    match;
  const isoTz = tz.toUpperCase() === "Z" ? "Z" : tz.replace(/'/g, "");
  let tzSuffix = "";
  if (isoTz === "Z") {
    tzSuffix = " (UTC)";
  } else if (/^[+-]\d{4}$/.test(isoTz)) {
    tzSuffix = ` (UTC${isoTz.slice(0, 3)}:${isoTz.slice(3)})`;
  }
  const isoString =
    isoTz === "Z"
      ? `${year}-${month}-${day}T${hour}:${minute}:${second}Z`
      : /^[+-]\d{4}$/.test(isoTz)
        ? `${year}-${month}-${day}T${hour}:${minute}:${second}${isoTz.slice(0, 3)}:${isoTz.slice(3)}`
        : null;
  if (isoString) {
    const parsed = new Date(isoString);
    if (!Number.isNaN(parsed.getTime())) {
      return `本机时间 ${parsed.toLocaleString()}${tzSuffix}`;
    }
  }
  return `${year}-${month}-${day} ${hour}:${minute}:${second}${tzSuffix}`;
}

export function explainDocMdp(permission: number | null): string {
  if (permission === null) return "未设置 DocMDP 认证级别";
  return DOC_MDP_LABELS[permission] ?? `自定义 DocMDP 权限级别 P=${permission}`;
}

export function explainByteRange(byteRange: readonly number[]): string {
  if (byteRange.length !== 4) {
    return byteRange.length > 0 ? "非标准 4 元 ByteRange 数组" : "未声明字节范围";
  }
  const [off1 = 0, len1 = 0, off2 = 0, len2 = 0] = byteRange;
  const gap = Math.max(0, off2 - (off1 + len1));
  const totalSigned = len1 + len2;
  const totalEnd = off2 + len2;
  return `分段1 [${off1}, +${len1} B] + 分段2 [${off2}, +${len2} B]，跳过中间 /Contents 十六进制槽位 ${gap.toLocaleString()} B，共校验 ${totalSigned.toLocaleString()} / ${totalEnd.toLocaleString()} B`;
}

export function explainCmsVersion(version: number | null): string {
  if (version === null) return "未读取到 CMS SignedData 版本";
  if (version === 1) return "RFC 5652 SignedData v1（使用 IssuerAndSerialNumber 标识签名者）";
  if (version === 3)
    return "RFC 5652 SignedData v3（支持主体密钥标识符 SubjectKeyIdentifier 或扩展）";
  if (version === 4) return "RFC 5652 SignedData v4（支持新版证书集或属性证书）";
  if (version === 5) return "RFC 5652 SignedData v5（混合摘要或扩展版本）";
  return `CMS SignedData v${version}`;
}

export function explainSignerInfoVersion(version: number | null): string {
  if (version === null) return "未读取到 SignerInfo 版本";
  if (version === 1) return "SignerInfo v1（按颁发者与序列号定位签名证书）";
  if (version === 3) return "SignerInfo v3（按 SubjectKeyIdentifier 定位签名证书）";
  return `SignerInfo v${version}`;
}

export function explainDigestAlgorithm(oid: string | null, name: string | null): string {
  if (oid && DIGEST_OID_LABELS[oid]) return DIGEST_OID_LABELS[oid];
  if (name) return `${name} 密码学摘要算法`;
  return "未识别的摘要算法";
}

export function explainSignatureMechanism(oid: string | null, name: string | null): string {
  if (oid && MECHANISM_OID_LABELS[oid]) return MECHANISM_OID_LABELS[oid];
  if (name) return `${name} 非对称签名机制`;
  return "未识别的签名机制";
}

export function explainSigningTimeSource(source: string, isTimestampSig: boolean): string {
  const base =
    source === "TIMESTAMP"
      ? "取自签章内嵌 RFC 3161 TSA 可信时间戳，具备第三方授时防篡改效力"
      : source === "SIGNER_CLOCK"
        ? "取自签名者本机时钟（/M 或 CMS signingTime 属性），仅代表声明时间"
        : "未携带签名时间信息";
  return isTimestampSig ? `${base}；当前字段本身为文档级时间戳（DocTimeStamp）` : base;
}

export function explainKeyUsage(bitName: string): string {
  return KEY_USAGE_LABELS[bitName] ?? bitName;
}

export function normalizeEkuRawAndExplain(rawItem: string): { raw: string; label: string } {
  const parenMatch = rawItem.match(/^([^(]+)\s*\(([\d.]+)\)$/);
  if (parenMatch) {
    const [, alias = "", oid = ""] = parenMatch;
    return {
      raw: oid.trim(),
      label: EKU_OID_LABELS[oid.trim()] ?? alias.trim(),
    };
  }
  const trimmed = rawItem.trim();
  return {
    raw: trimmed,
    label: EKU_OID_LABELS[trimmed] ?? `自定义扩展用途 OID (${trimmed})`,
  };
}

export function explainCertVersion(version: number): { raw: string; label: string } {
  const derValue = Math.max(0, version - 1);
  return {
    raw: `DER version=${derValue} (v${version})`,
    label: version === 3 ? "X.509 v3（支持扩展字段：密钥用途 / 基本约束等）" : `X.509 v${version}`,
  };
}

export function explainBasicConstraints(
  basicConstraints: number | null | undefined,
  isCa: boolean,
  selfSigned: boolean,
): { raw: string; label: string } {
  const raw =
    basicConstraints !== null && basicConstraints !== undefined
      ? `basicConstraints=${basicConstraints}`
      : `cA=${isCa ? "TRUE" : "FALSE"}`;
  const role = isCa
    ? basicConstraints !== null && basicConstraints !== undefined && basicConstraints > 0
      ? `CA 机构证书（允许下级路径深度 ≤ ${basicConstraints}）`
      : "CA 机构证书（可签发证书）"
    : "终端实体证书（End-Entity，不可签发下级证书）";
  return {
    raw: `${raw}${selfSigned ? ", subject==issuer" : ""}`,
    label: selfSigned ? `${role} · 自签名（根证书或自签测试证书）` : role,
  };
}

export function explainCertValidity(notBefore: string | null, notAfter: string | null): string {
  const now = Date.now();
  const start = notBefore ? Date.parse(notBefore) : Number.NaN;
  const end = notAfter ? Date.parse(notAfter) : Number.NaN;
  const startText = !Number.isNaN(start) ? new Date(start).toLocaleString() : "-";
  const endText = !Number.isNaN(end) ? new Date(end).toLocaleString() : "-";
  let status = "";
  if (!Number.isNaN(start) && now < start) {
    status = " · 尚未生效";
  } else if (!Number.isNaN(end) && now > end) {
    status = " · 已过期";
  } else if (!Number.isNaN(start) && !Number.isNaN(end)) {
    status = " · 当前处于有效期内";
  }
  return `本地时间 ${startText} 至 ${endText}${status}`;
}
