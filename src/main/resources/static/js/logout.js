document.getElementById('logout-button').addEventListener('click', async () => {
    try {
        await fetch('/api/logout', {
            method: 'POST',
        });
    } finally {
        // Forget this user's calendar range and Reports selection so the next user starts clean
        sessionStorage.clear();
        window.location.href = '/';
    }
});