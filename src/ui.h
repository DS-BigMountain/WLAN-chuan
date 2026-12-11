#pragma once
#include <algorithm>
#include <d2d1.h>
#include <dwrite.h>
#include <string>

namespace ui {
// The same device-independent drawing primitives are used for the main surface
// and buffered native controls. Native controls retain keyboard and UIA behavior.
struct Canvas {
    ID2D1RenderTarget *target;
    ID2D1SolidColorBrush *brush = nullptr;
    ID2D1StrokeStyle *roundStroke = nullptr;
    explicit Canvas(ID2D1RenderTarget *t) : target(t) {
        target->CreateSolidColorBrush(D2D1::ColorF(0.f, 0.f, 0.f), &brush);
        ID2D1Factory *factory = nullptr;
        target->GetFactory(&factory);
        if (factory) {
            auto props = D2D1::StrokeStyleProperties(
                D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND,
                D2D1_LINE_JOIN_ROUND, 2.f, D2D1_DASH_STYLE_SOLID, 0.f);
            factory->CreateStrokeStyle(props, nullptr, 0, &roundStroke);
            factory->Release();
        }
    }
    ~Canvas() {
        if (roundStroke)
            roundStroke->Release();
        if (brush)
            brush->Release();
    }
    void Color(float gray) {
        brush->SetColor(D2D1::ColorF(gray, gray, gray));
    }
    void BoxColor(float x, float y, float w, float h, float radius, D2D1_COLOR_F fill,
                  D2D1_COLOR_F border = D2D1::ColorF(0, 0.f), float borderWidth = 1.f) {
        auto rectangle = D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + h), radius, radius);
        if (fill.a > 0.f) {
            brush->SetColor(fill);
            target->FillRoundedRectangle(rectangle, brush);
        }
        if (border.a > 0.f) {
            brush->SetColor(border);
            target->DrawRoundedRectangle(rectangle, brush, borderWidth);
        }
    }
    void DashedBoxColor(float x, float y, float w, float h, float radius, D2D1_COLOR_F fill,
                        D2D1_COLOR_F border) {
        BoxColor(x, y, w, h, radius, fill);
        ID2D1Factory *factory = nullptr;
        ID2D1StrokeStyle *stroke = nullptr;
        target->GetFactory(&factory);
        const float dashes[] = {4.5f, 3.5f};
        auto properties = D2D1::StrokeStyleProperties(
            D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND, D2D1_CAP_STYLE_ROUND,
            D2D1_LINE_JOIN_ROUND, 2.f, D2D1_DASH_STYLE_CUSTOM, 0.f);
        if (factory && SUCCEEDED(factory->CreateStrokeStyle(properties, dashes, 2, &stroke))) {
            brush->SetColor(border);
            target->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + h), radius, radius),
                                         brush, 1.f, stroke);
            stroke->Release();
        }
        if (factory) factory->Release();
    }
    void LineColor(float x, float y, float x2, float y2, D2D1_COLOR_F color, float weight = 1.f) {
        if (!brush) return;
        brush->SetColor(color);
        target->DrawLine(D2D1::Point2F(x, y), D2D1::Point2F(x2, y2), brush, weight, roundStroke);
    }
    void TextColor(const std::wstring &s, float x, float y, float w, float h, IDWriteTextFormat *font,
                   D2D1_COLOR_F color, DWRITE_TEXT_ALIGNMENT align = DWRITE_TEXT_ALIGNMENT_LEADING) {
        if (!brush || !font) return;
        font->SetTextAlignment(align);
        font->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
        font->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
        brush->SetColor(color);
        target->DrawTextW(s.c_str(), static_cast<UINT32>(s.size()), font, D2D1::RectF(x, y, x + w, y + h),
                          brush, D2D1_DRAW_TEXT_OPTIONS_CLIP);
    }
    static float MeasureTextWidth(IDWriteFactory *write, const std::wstring &s, IDWriteTextFormat *font, float maxWidth = 2000.f) {
        if (!write || !font || s.empty()) return 0.f;
        IDWriteTextLayout *layout = nullptr;
        float width = 0.f;
        if (SUCCEEDED(write->CreateTextLayout(s.c_str(), static_cast<UINT32>(s.size()), font, maxWidth, 200.f, &layout)) && layout) {
            layout->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
            DWRITE_TEXT_METRICS metrics{};
            if (SUCCEEDED(layout->GetMetrics(&metrics)))
                width = metrics.widthIncludingTrailingWhitespace;
            layout->Release();
        }
        return width;
    }
    void IconText(IDWriteFactory *write, int glyph, const std::wstring &s, float x, float y, float w, float h,
                  IDWriteTextFormat *font, D2D1_COLOR_F textColor, float iconGray,
                  float iconSize = 15.f, float gap = 6.f, bool centered = true) {
        const float factor = iconSize / 24.f;
        const float iconY = y + (h - iconSize) * 0.5f;
        if (centered) {
            const float textW = MeasureTextWidth(write, s, font, std::max(0.f, w - iconSize - gap));
            const float totalW = iconSize + gap + textW;
            const float startX = x + std::max(0.f, (w - totalW) * 0.5f);
            Icon(glyph, startX, iconY, iconGray, factor);
            const float textX = startX + iconSize + gap;
            TextColor(s, textX, y, std::max(0.f, x + w - textX), h, font, textColor, DWRITE_TEXT_ALIGNMENT_LEADING);
        } else {
            Icon(glyph, x, iconY, iconGray, factor);
            const float textX = x + iconSize + gap;
            TextColor(s, textX, y, std::max(0.f, x + w - textX), h, font, textColor, DWRITE_TEXT_ALIGNMENT_LEADING);
        }
    }
    void CircleColor(float x, float y, float radius, D2D1_COLOR_F color, bool fill = true) {
        if (!brush) return;
        brush->SetColor(color);
        auto e = D2D1::Ellipse(D2D1::Point2F(x, y), radius, radius);
        if (fill)
            target->FillEllipse(e, brush);
        else
            target->DrawEllipse(e, brush, 1.5f, roundStroke);
    }
    void Box(float x, float y, float w, float h, float radius, float fill, float border = -1) {
        auto r = D2D1::RoundedRect(D2D1::RectF(x, y, x + w, y + h), radius, radius);
        if (fill >= 0.f) {
            Color(fill);
            target->FillRoundedRectangle(r, brush);
        }
        if (border >= 0.f) {
            Color(border);
            target->DrawRoundedRectangle(r, brush, 1.f);
        }
    }
    void Line(float x, float y, float x2, float y2, float gray, float weight = 1.5f) {
        Color(gray);
        target->DrawLine(D2D1::Point2F(x, y), D2D1::Point2F(x2, y2), brush, weight, roundStroke);
    }
    void Chevron(float x, float y, bool expanded, float gray = .45f) {
        if (expanded) {
            Line(x - 3.5f, y - 1.75f, x, y + 2.f, gray, 1.5f);
            Line(x, y + 2.f, x + 3.5f, y - 1.75f, gray, 1.5f);
        } else {
            Line(x - 1.75f, y - 3.5f, x + 2.f, y, gray, 1.5f);
            Line(x + 2.f, y, x - 1.75f, y + 3.5f, gray, 1.5f);
        }
    }
    void Circle(float x, float y, float radius, float gray, bool fill = false, float weight = 1.5f) {
        Color(gray);
        auto e = D2D1::Ellipse(D2D1::Point2F(x, y), radius, radius);
        if (fill)
            target->FillEllipse(e, brush);
        else
            target->DrawEllipse(e, brush, weight, roundStroke);
    }
    void Text(const std::wstring &s, float x, float y, float w, float h, IDWriteTextFormat *font, float gray,
              DWRITE_TEXT_ALIGNMENT align = DWRITE_TEXT_ALIGNMENT_LEADING) {
        if (!brush || !font)
            return;
        font->SetTextAlignment(align);
        font->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
        font->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
        Color(gray);
        target->DrawTextW(s.c_str(), static_cast<UINT32>(s.size()), font, D2D1::RectF(x, y, x + w, y + h),
                          brush, D2D1_DRAW_TEXT_OPTIONS_CLIP);
    }
    // Icons use a 24 DIP grid with rounded stroke caps/joins for clean geometric precision.
    void Icon(int kind, float x, float y, float gray, float factor = 1) {
        auto old = D2D1::Matrix3x2F::Identity();
        target->GetTransform(&old);
        target->SetTransform(D2D1::Matrix3x2F::Scale(factor, factor) * D2D1::Matrix3x2F::Translation(x, y) *
                             old);
        const float sw = 1.75f;
        switch (kind) {
        case 0: // transfer arrows
            Line(4, 7.5f, 19.5f, 7.5f, gray, sw);
            Line(15.5f, 3.5f, 19.5f, 7.5f, gray, sw);
            Line(19.5f, 7.5f, 15.5f, 11.5f, gray, sw);
            Line(20, 16.5f, 4.5f, 16.5f, gray, sw);
            Line(8.5f, 12.5f, 4.5f, 16.5f, gray, sw);
            Line(4.5f, 16.5f, 8.5f, 20.5f, gray, sw);
            break;
        case 1: // monitor / device (transparent screen stroke)
            Color(gray);
            target->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(3, 4, 21, 16.5f), 2.2f, 2.2f), brush, sw, roundStroke);
            Line(12, 16.5f, 12, 20.5f, gray, sw);
            Line(8, 20.5f, 16, 20.5f, gray, sw);
            break;
        case 2: // file
            Color(gray);
            target->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(5, 3, 19, 21), 2.2f, 2.2f), brush, sw, roundStroke);
            Line(9, 10, 15, 10, gray, sw);
            Line(9, 14, 15, 14, gray, sw);
            break;
        case 3: // folder
            Line(3, 6.5f, 3, 19.5f, gray, sw);
            Line(3, 19.5f, 21, 19.5f, gray, sw);
            Line(21, 19.5f, 21, 8.5f, gray, sw);
            Line(21, 8.5f, 11.8f, 8.5f, gray, sw);
            Line(11.8f, 8.5f, 9.2f, 5.5f, gray, sw);
            Line(9.2f, 5.5f, 3, 5.5f, gray, sw);
            Line(3, 5.5f, 3, 6.5f, gray, sw);
            break;
        case 4: // settings gear
            Circle(12, 12, 6.2f, gray, false, sw);
            Circle(12, 12, 2.4f, gray, false, sw);
            Line(12, 2.5f, 12, 5.2f, gray, sw);
            Line(12, 18.8f, 12, 21.5f, gray, sw);
            Line(2.5f, 12, 5.2f, 12, gray, sw);
            Line(18.8f, 12, 21.5f, 12, gray, sw);
            Line(5.3f, 5.3f, 7.2f, 7.2f, gray, sw);
            Line(16.8f, 16.8f, 18.7f, 18.7f, gray, sw);
            Line(5.3f, 18.7f, 7.2f, 16.8f, gray, sw);
            Line(16.8f, 7.2f, 18.7f, 5.3f, gray, sw);
            break;
        case 5: // connect / link
            Line(10, 7.5f, 6.5f, 7.5f, gray, sw);
            Line(6.5f, 7.5f, 4, 10, gray, sw);
            Line(4, 10, 4, 14, gray, sw);
            Line(4, 14, 6.5f, 16.5f, gray, sw);
            Line(6.5f, 16.5f, 10, 16.5f, gray, sw);
            Line(14, 7.5f, 17.5f, 7.5f, gray, sw);
            Line(17.5f, 7.5f, 20, 10, gray, sw);
            Line(20, 10, 20, 14, gray, sw);
            Line(20, 14, 17.5f, 16.5f, gray, sw);
            Line(17.5f, 16.5f, 14, 16.5f, gray, sw);
            Line(8.5f, 12, 15.5f, 12, gray, sw);
            break;
        case 6: { // refresh open arc + arrowhead
            ID2D1Factory *factory = nullptr;
            target->GetFactory(&factory);
            ID2D1PathGeometry *geo = nullptr;
            if (factory && SUCCEEDED(factory->CreatePathGeometry(&geo)) && geo) {
                ID2D1GeometrySink *sink = nullptr;
                if (SUCCEEDED(geo->Open(&sink)) && sink) {
                    sink->BeginFigure(D2D1::Point2F(19.5f, 10.5f), D2D1_FIGURE_BEGIN_HOLLOW);
                    sink->AddArc(D2D1::ArcSegment(
                        D2D1::Point2F(18.5f, 16.2f), D2D1::SizeF(7.6f, 7.6f), 0.f,
                        D2D1_SWEEP_DIRECTION_COUNTER_CLOCKWISE, D2D1_ARC_SIZE_LARGE));
                    sink->EndFigure(D2D1_FIGURE_END_OPEN);
                    sink->Close();
                    sink->Release();
                }
                Color(gray);
                target->DrawGeometry(geo, brush, sw, roundStroke);
                geo->Release();
            } else {
                Circle(12, 12, 7.2f, gray, false, sw);
            }
            if (factory) factory->Release();
            Line(19.6f, 4.5f, 19.6f, 10.5f, gray, sw);
            Line(19.6f, 10.5f, 13.8f, 10.5f, gray, sw);
            break;
        }
        case 7: // upload
            Line(12, 15.5f, 12, 4, gray, sw);
            Line(7.5f, 8.5f, 12, 4, gray, sw);
            Line(12, 4, 16.5f, 8.5f, gray, sw);
            Line(4.5f, 14.5f, 4.5f, 20, gray, sw);
            Line(4.5f, 20, 19.5f, 20, gray, sw);
            Line(19.5f, 20, 19.5f, 14.5f, gray, sw);
            break;
        case 8: // Web globe
            Circle(12, 12, 8.5f, gray, false, sw);
            Color(gray);
            target->DrawEllipse(D2D1::Ellipse(D2D1::Point2F(12, 12), 3.8f, 8.5f), brush, sw, roundStroke);
            Line(3.5f, 12, 20.5f, 12, gray, sw);
            break;
        case 9: // Ping crosshair
            Circle(12, 12, 7.5f, gray, false, sw);
            Circle(12, 12, 2.5f, gray, false, sw);
            Line(12, 2, 12, 5.2f, gray, sw);
            Line(12, 18.8f, 12, 22, gray, sw);
            Line(2, 12, 5.2f, 12, gray, sw);
            Line(18.8f, 12, 22, 12, gray, sw);
            break;
        case 10: // note / edit
            Line(5, 18, 6.2f, 13.2f, gray, sw);
            Line(6.2f, 13.2f, 15.8f, 3.6f, gray, sw);
            Line(15.8f, 3.6f, 20.4f, 8.2f, gray, sw);
            Line(20.4f, 8.2f, 10.8f, 17.8f, gray, sw);
            Line(10.8f, 17.8f, 5, 18, gray, sw);
            Line(4, 21.2f, 20, 21.2f, gray, sw);
            break;
        case 11: // delete / trash
            Line(4.5f, 6.5f, 19.5f, 6.5f, gray, sw);
            Line(9, 3.8f, 15, 3.8f, gray, sw);
            Line(6.5f, 9, 7.5f, 20, gray, sw);
            Line(7.5f, 20, 16.5f, 20, gray, sw);
            Line(16.5f, 20, 17.5f, 9, gray, sw);
            Line(10.2f, 10.5f, 10.2f, 16.5f, gray, sw);
            Line(13.8f, 10.5f, 13.8f, 16.5f, gray, sw);
            break;
        case 12: // browser window
            Color(gray);
            target->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(2.5f, 3.5f, 21.5f, 20.5f), 2.2f, 2.2f), brush, sw, roundStroke);
            Line(2.5f, 8.5f, 21.5f, 8.5f, gray, sw);
            Circle(6, 6.f, .8f, gray, true);
            Circle(9, 6.f, .8f, gray, true);
            break;
        case 13: // stop
            Color(gray);
            target->DrawRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(5.5f, 5.5f, 18.5f, 18.5f), 2.2f, 2.2f), brush, sw, roundStroke);
            break;
        }
        target->SetTransform(old);
    }
};
} // namespace ui
