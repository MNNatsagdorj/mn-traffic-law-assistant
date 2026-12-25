import type { ReactNode } from 'react';
import { useLaws } from '../laws/LawsContext';
import { dayOf, lawTitle, safeUrl } from '../lib/format';
import { ExternalIcon, PhoneIcon } from '../ui/icons';

/** Dialled, not asked: someone at an accident needs a number, not an answer. */
const EMERGENCY = [
  { number: '102', name: 'Цагдаа' },
  { number: '103', name: 'Түргэн тусламж' },
  { number: '105', name: 'Онцгой байдал' },
];

/**
 * Тусламж: the emergency numbers, what this service is and is not, the laws
 * it answers from, and what happens to a question. The wording about stored
 * questions states what the backend does (qa_log: encrypted text, hashed
 * address, deleted after config qa_log_retention_days = 365); change one and
 * the other must follow.
 */
export function HelpPage() {
  const { byId, failed, ensure } = useLaws();
  const laws = [...byId.values()]
    .map(law => ({ id: law.id ?? '', title: lawTitle(law), day: dayOf(law.fetchedAt), url: safeUrl(law.sourceUrl) }))
    .filter(law => law.title)
    .sort((a, b) => a.title!.localeCompare(b.title!, 'mn'));

  return (
    <section className="flex-1 overflow-y-auto px-4 sm:px-6 py-5">
      <div className="max-w-[660px] mx-auto space-y-4 pb-6">
        <h2 className="text-[22px] font-bold tracking-[-0.02em]">Тусламж</h2>

        <Block title="Яаралтай тусламж" note="Хүн гэмтсэн, аюултай нөхцөл үүссэн бол эхлээд утсаар мэдэгдээрэй.">
          <ul className="grid grid-cols-3 gap-2">
            {EMERGENCY.map(line => (
              <li key={line.number}>
                <a href={`tel:${line.number}`}
                   className="flex flex-col items-center gap-1 rounded-xl border border-line bg-surface px-2 py-3 hover:border-accent/50 press">
                  <PhoneIcon className="w-4 h-4 text-danger" />
                  <span className="tabular text-[21px] font-bold leading-none">{line.number}</span>
                  <span className="text-[13px] text-muted text-center leading-tight">{line.name}</span>
                </a>
              </li>
            ))}
          </ul>
        </Block>

        <Block title="Энэ үйлчилгээний тухай">
          <ul className="space-y-1.5 text-[15px] leading-[1.6] list-disc pl-4 marker:text-muted">
            <li>
              Замын хөдөлгөөний хууль тогтоомжийн бичвэрээс хайж, холбогдох заалтыг эх сурвалжтай нь тайлбарладаг
              мэдээллийн туслах.
            </li>
            <li>
              Торгуулийн хэмжээ, хугацааны тоог хуулийн бичвэрээс авдаг; эх заалттай тулган шалгаагүй тоог харуулдаггүй.
              Хариултыг бичиж байх үед харагдах бичвэр урьдчилсан бөгөөд шалгасан хариулт түүний оронд гарна.
            </li>
            <li>
              Хууль зүйн зөвлөгөө биш. Таны хэргийн эцсийн шийдвэрийг эрх бүхий албан тушаалтан, эсхүл шүүх гаргана.
            </li>
            <li>
              Хариулт алдаатай, дутуу байж болно. Чухал шийдвэр гаргахын өмнө эх заалтыг уншиж, холбогдох
              байгууллагаас лавлана уу.
            </li>
          </ul>
        </Block>

        <Block title="Ашигладаг хууль тогтоомж" note="Бичвэрийг legalinfo.mn сайтаас авсан. Огноо нь бичвэрийг авсан өдөр.">
          {laws.length > 0 ? (
            <ul className="rounded-xl border border-line divide-y divide-line overflow-hidden" data-testid="laws">
              {laws.map(law => (
                <li key={law.id} className="flex items-center justify-between gap-3 px-3 py-2.5">
                  <div className="min-w-0">
                    {law.url ? (
                      <a href={law.url} target="_blank" rel="noopener noreferrer"
                         className="inline-flex items-start gap-1.5 py-1 text-[15px] font-medium leading-snug hover:text-accent transition-colors">
                        <span className="break-words">{law.title}</span>
                        <ExternalIcon className="w-3.5 h-3.5 text-muted shrink-0 mt-0.5" />
                      </a>
                    ) : <span className="text-[15px] font-medium leading-snug break-words">{law.title}</span>}
                  </div>
                  {law.day && <span className="tabular text-[13px] text-muted shrink-0">{law.day}</span>}
                </li>
              ))}
            </ul>
          ) : failed ? (
            <div className="flex items-center justify-between gap-3">
              <p role="alert" className="text-[15px] text-muted">Жагсаалтыг уншиж чадсангүй.</p>
              <button type="button" onClick={ensure}
                      className="h-11 px-4 rounded-lg border border-line bg-surface text-[14px] font-medium hover:border-accent/50 press shrink-0">
                Дахин оролдох
              </button>
            </div>
          ) : <p className="text-[15px] text-muted">Уншиж байна…</p>}
        </Block>

        <Block title="Таны асуултын тухай">
          <ul className="space-y-1.5 text-[15px] leading-[1.6] list-disc pl-4 marker:text-muted">
            <li>Нэвтрэх шаардлагагүй. Нэр, регистрийн дугаар, улсын дугаараа бичих хэрэггүй.</li>
            <li>
              Асуулт, хариултыг үйлчилгээний чанарыг шалгах зорилгоор шифрлэн хадгалж, нэг жилийн дараа устгана.
            </li>
            <li>IP хаягийг ил хадгалахгүй: зөвхөн буцааж сэргээх боломжгүй хэш утгыг нь хадгална.</li>
            <li>
              Хадгалсан асуултыг зөвхөн эрх бүхий ажилтан шалтгаанаа бичиж байж нээх бөгөөд нээсэн тохиолдол бүр
              бүртгэгдэнэ.
            </li>
            <li>Энэ хөтөч дээр асуулт, хариулт хадгалагдахгүй: хуудсыг хаахад арилна.</li>
          </ul>
        </Block>
      </div>
    </section>
  );
}

function Block({ title, note, children }: { title: string; note?: string; children: ReactNode }) {
  return (
    <section className="bg-card border border-line rounded-card p-4 space-y-3">
      <div>
        <h3 className="text-[16px] font-semibold">{title}</h3>
        {note && <p className="text-[14px] text-muted leading-snug">{note}</p>}
      </div>
      {children}
    </section>
  );
}
