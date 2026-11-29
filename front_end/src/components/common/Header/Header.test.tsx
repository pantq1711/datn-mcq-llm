import { render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { describe, expect, it, vi } from "vitest";

import indexHtml from "../../../../index.html?raw";
import Header from "./Header";

vi.mock("../../../context/AuthContext", () => ({
    useAuth: () => ({
        token: "test-token",
        setToken: vi.fn(),
        user: { id: 1, email: "gv@example.com", name: "Cô Lan", role: "TEACHER" },
        setUser: vi.fn(),
        initializing: false,
    }),
}));

vi.mock("../../../features/auth/services/authApi", () => ({
    logout: vi.fn(),
}));

describe("Header và tiêu đề trang", () => {
    it("hiển thị tên ứng dụng là 'Soạn đề' ở chế độ mặc định và chế độ auth", () => {
        const { rerender } = render(
            <MemoryRouter>
                <Header />
            </MemoryRouter>
        );

        expect(screen.getByRole("heading", { level: 4 })).toHaveTextContent(/^Soạn đề$/);
        expect(screen.getByText("Cô Lan")).toBeInTheDocument();

        rerender(
            <MemoryRouter>
                <Header variant="auth" />
            </MemoryRouter>
        );

        expect(screen.getByRole("heading", { level: 4 })).toHaveTextContent(/^Soạn đề$/);
        expect(screen.queryByText("Cô Lan")).not.toBeInTheDocument();
    });

    it("đặt thẻ <title> trong index.html là 'Soạn đề'", () => {
        expect(indexHtml).toMatch(/<title>Soạn đề<\/title>/);
    });
});
