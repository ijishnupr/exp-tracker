import writeXlsxFile from 'write-excel-file'
import { format } from 'date-fns'
import { buildWorkbook } from './excelSheets'
import { blobToBase64, callNative, isAndroidApp } from './native'

/**
 * Writes a two-sheet .xlsx (transactions + per-type category summary) and
 * hands it to the browser as a download.
 *
 * @param entries     rows with { date: Date, type, category, amount, note }
 * @param currency    ISO code, used for the cells' number format
 * @param categories  the user's category list, for resolving labels
 * @param label       goes into the filename, e.g. "Sep-2026" or "all-time"
 */
export async function exportToExcel(
  entries,
  { currency = 'INR', categories = [], label = 'export' } = {},
) {
  if (!entries.length) throw new Error('Nothing to export — no entries in this range.')

  const { data, sheets, columns } = buildWorkbook(entries, currency, categories)
  const fileName = `transactions-${label}-${format(new Date(), 'yyyy-MM-dd')}.xlsx`

  if (isAndroidApp) {
    // A WebView cannot download a generated file, so the app saves it through
    // Android's own "save to" picker.
    const blob = await writeXlsxFile(data, { sheets, columns, stickyRowsCount: 1 })
    const { saved } = await callNative('saveFile', {
      name: fileName,
      mime: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      base64: await blobToBase64(blob),
    })
    if (!saved) throw new Error('Export cancelled.')
    return fileName
  }

  await writeXlsxFile(data, { sheets, columns, stickyRowsCount: 1, fileName })

  return fileName
}
