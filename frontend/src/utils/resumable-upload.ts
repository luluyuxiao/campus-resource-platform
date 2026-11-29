import SparkMD5 from 'spark-md5'
import { completeUploadSession, getUploadSession, startUploadSession, uploadSessionPart } from '../api/files'
import { UploadState, type UploadSessionConfig } from '../types/file'
import { ApiBusinessError } from './request'

interface UploadCallbacks {
  preparing: (percent: number) => void
  progress: (percent: number) => void
  session: (id: string) => void
  completing: () => void
}

export async function uploadResumableFile(file: File, config: UploadSessionConfig, signal: AbortSignal, callbacks: UploadCallbacks) {
  if (!config.enabled || file.size > config.maxFileSize) throw new Error('文件超过分片上传大小限制。')
  if (!globalThis.crypto?.subtle) throw new Error('分片上传需要 HTTPS 或 localhost。')
  const { partSize } = config
  const partCount = Math.ceil(file.size / partSize)
  const md5 = new SparkMD5.ArrayBuffer()
  const hashes: string[] = []
  const partAt = (index: number) => file.slice(index * partSize, Math.min((index + 1) * partSize, file.size))

  for (let index = 0; index < partCount; index += 1) {
    signal.throwIfAborted()
    const bytes = await partAt(index).arrayBuffer()
    md5.append(bytes)
    const digest = new Uint8Array(await globalThis.crypto.subtle.digest('SHA-256', bytes))
    hashes.push(Array.from(digest, (byte) => byte.toString(16).padStart(2, '0')).join(''))
    callbacks.preparing(Math.round((index + 1) * 100 / partCount))
  }
  signal.throwIfAborted()

  const session = await startUploadSession({ fileName: file.name, fileSize: file.size, fileMd5: md5.end(), partSha256: hashes }, signal)
  signal.throwIfAborted()
  callbacks.session(session.sessionId)
  if (session.state === UploadState.Open) {
    const ready = new Set(session.uploadedParts)
    const sent = Array.from({ length: partCount }, (_, index) => ready.has(index) ? partAt(index).size : 0)
    const pending = hashes.map((_, index) => index).filter((index) => !ready.has(index))
    const updateProgress = () => callbacks.progress(Math.min(99, Math.floor(sent.reduce((total, current) => total + current, 0) * 100 / file.size)))
    let next = 0
    let failed: unknown
    updateProgress()

    async function worker() {
      while (next < pending.length && failed === undefined) {
        const index = pending[next++]!
        const part = partAt(index)
        try {
          await retryPart(
            () => uploadSessionPart(session.sessionId, index, part, hashes[index]!, signal, (bytes) => {
              sent[index] = Math.min(bytes, part.size)
              updateProgress()
            }),
            signal,
          )
          sent[index] = part.size
          updateProgress()
        } catch (error) {
          failed ??= error
        }
      }
    }
    await Promise.all(Array.from({ length: Math.min(3, pending.length) }, () => worker()))
    if (failed !== undefined) throw failed
  } else if (session.state !== UploadState.Completing && session.state !== UploadState.Completed) {
    throw new Error('上传会话已关闭，请重新选择文件。')
  }

  signal.throwIfAborted()
  callbacks.completing()
  return waitForCompletion(session.sessionId, signal)
}

async function retryPart(send: () => Promise<void>, signal: AbortSignal) {
  for (let retry = 0; ; retry += 1) {
    signal.throwIfAborted()
    try {
      await send()
      return
    } catch (error) {
      if (retry >= 2 || !(error instanceof ApiBusinessError) || ![-1, 42901, 50301].includes(error.code)) throw error
      await delay(350 * (retry + 1), signal)
    }
  }
}

async function waitForCompletion(id: string, signal: AbortSignal) {
  try {
    return await completeUploadSession(id, signal)
  } catch (error) {
    if (!(error instanceof ApiBusinessError) || ![-1, 40901, 42901, 50301].includes(error.code)) throw error
    const deadline = Date.now() + 120_000
    while (Date.now() < deadline) {
      signal.throwIfAborted()
      const latest = await getUploadSession(id, signal).catch((statusError) => {
        if (statusError instanceof ApiBusinessError && [-1, 42901, 50301].includes(statusError.code)) return undefined
        throw statusError
      })
      if (latest?.state === UploadState.Completed) return completeUploadSession(id, signal)
      if (latest && latest.state !== UploadState.Completing) throw error
      await delay(1500, signal)
    }
    throw new Error('服务端仍在处理文件，稍后重试可恢复本次上传。')
  }
}

function delay(milliseconds: number, signal: AbortSignal) {
  signal.throwIfAborted()
  return new Promise<void>((resolve, reject) => {
    const abort = () => {
      clearTimeout(timer)
      reject(signal.reason)
    }
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', abort)
      resolve()
    }, milliseconds)
    signal.addEventListener('abort', abort, { once: true })
  })
}
